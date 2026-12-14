// PROMPT_JIRA: the Jira tab of "Cấu hình dự án" (FR-161 → FR-169, FR-186) and the Jira cards of a ticket room (FR-174 → FR-183).
// Everything here shows only while the project's integration is on (FR-161); DevMap never changes a Jira status.
import { t } from "../i18n.js";
import { api, el, fill, showError } from "../lib.js";

const base = (project) => `/api/projects/${encodeURIComponent(project)}`;
const taskBase = (project, id) => `${base(project)}/tasks/${encodeURIComponent(id)}/jira`;
const rerender = () => window.dispatchEvent(new HashChangeEvent("hashchange"));

/** FR-182: the issue key as a chip that opens the issue on Jira (a span: it may sit inside a link to the ticket). */
export function jiraChip(cfg, key) {
  if (!cfg?.enabled || !key) {
    return null;
  }
  return el("span", {
    class: "chip-jira", role: "link", tabindex: "0", title: t("jira.open"),
    onclick: (e) => {
      e.preventDefault();
      e.stopPropagation();
      window.open(`${cfg.url}/browse/${encodeURIComponent(key)}`, "_blank", "noopener");
    }
  }, key);
}

/** FR-183: "Jira nên là: …" from the editable table, display only; the button just opens the issue. */
export function statusHint(cfg, task) {
  if (!cfg?.enabled || !cfg.options?.statusHint || !task.externalRef) {
    return null;
  }
  const s = task.status === "paused" ? task.previousStatus : task.status;
  const hint = cfg.statusHints?.[s];
  return hint ? [el("dt", {}, "Jira"), el("dd", {}, t("jira.should", { status: hint }), " ", jiraChip(cfg, task.externalRef))] : null;
}

/** Menu ⋯ "Đẩy lên Jira" (FR-179): shows the push card again at any step. */
export function menuItem(cfg, project, task, error) {
  if (!cfg?.enabled) {
    return null;
  }
  return [t("jira.menuPush"), async () => {
    try {
      await api(`${taskBase(project, task.id)}/reopen`, { method: "POST" });
      rerender();
    } catch (err) {
      showError(error, err);
    }
  }];
}

// ------------------------------------------------------------------ room cards

const edits = new Map(); // project/id → the tree as the PMO is editing it, kept across refreshes of the room
const KIND = { EPIC: "Epic", PARENT: "", STORY: "", SUBTASK: "", EXISTING: "" };

/** Slot for the Jira card, filled once the card is read (the room never waits for it: AI titles may take a while).
 *  onState(state): told the card's state, so the Jira tab can flag a card that waits for the PMO. */
export function jiraCard(cfg, project, detail, error, onState = () => {}) {
  if (!cfg?.enabled) {
    return null;
  }
  const slot = el("div");
  api(taskBase(project, detail.task.id)).then((card) => {
    fill(slot, render(cfg, project, detail.task, card, slot, error) ?? el("p", { class: "muted small" }, t("jira.none")));
    onState(card.state);
  }).catch((err) => showError(slot, err));
  return slot;
}

function render(cfg, project, task, card, slot, error) {
  const k = `${project}/${task.id}`;
  if (card.state === "push") {
    return pushCard(cfg, project, task, card, k, slot, error);
  }
  if (card.state === "update") {
    return updateCard(cfg, project, task, card, slot, error);
  }
  if (card.state === "pending") {
    return el("section", { class: "card decision wait" }, el("h3", {}, t("jira.pendingTitle")),
      el("p", { class: "small" }, card.pending ?? ""), el("p", { class: "muted small" }, t("jira.pendingHint")),
      el("div", { class: "row decide" }, el("button", { type: "button", class: "primary", onclick: () => act(project, task, "retry", {}, slot, error) },
        t("jira.retryNow"))));
  }
  if (card.state === "pushed") {
    const keys = [...new Set(Object.values(card.keys))];
    return el("details", { class: "card note jira-done" },
      el("summary", {}, t("jira.pushed", { n: keys.length }), " ", jiraChip(cfg, card.top)),
      el("ul", { class: "small" }, Object.entries(card.keys).filter(([ref], i, all) => all.findIndex(([, v]) => v === card.keys[ref]) === i)
        .map(([ref, key]) => el("li", {}, jiraChip(cfg, key), " ", ref))));
  }
  return null;
}

const clone = (items) => items.map((i) => ({ ...i, refs: [...i.refs], acs: [...i.acs], dependsOn: [...i.dependsOn], labels: [...i.labels] }));

function pushCard(cfg, project, task, card, k, slot, error) {
  const saved = edits.get(k);
  const sameDraft = saved && saved.source === JSON.stringify(card.items);
  const state = sameDraft ? saved : { source: JSON.stringify(card.items), items: clone(card.items) };
  edits.set(k, state);
  const tree = el("ol", { class: "jira-tree" });
  const draw = () => fill(tree, state.items.map((item, i) => itemRow(cfg, card, state, item, i, draw)));
  draw();
  const send = el("button", { type: "button", class: "primary", disabled: !card.token, onclick: async () => {
    send.disabled = true;
    try {
      const r = await api(`${taskBase(project, task.id)}/push`, { method: "POST", body: { items: state.items } });
      edits.delete(k);
      if (r.queued) {
        showError(error, new Error(t("jira.queued")));
      }
      fill(slot, render(cfg, project, task, r.card, slot, error));
    } catch (err) {
      send.disabled = false;
      showError(error, err);
    }
  } }, card.errors.length || Object.keys(card.keys).length ? t("jira.pushRest") : t("jira.push"));
  // "Đề xuất lại": rebuild the list from plan.md (titles asked again, card edits dropped); nothing is sent to Jira
  const redraft = el("button", { type: "button", class: "secondary", title: t("jira.redraftHint"), onclick: async () => {
    // AI titles may take a while: show it is working, then say it is done (the new list may look the same as the old one)
    const buttons = [send, redraft, skip];
    buttons.forEach((b) => { b.disabled = true; });
    redraft.textContent = t("jira.redrafting");
    tree.setAttribute("aria-busy", "true");
    try {
      const fresh = await api(`${taskBase(project, task.id)}/redraft`, { method: "POST" });
      edits.delete(k);
      const next = render(cfg, project, task, fresh, slot, error);
      fill(slot, next);
      next?.querySelector("h3")?.after(el("p", { class: "ok small", role: "status" },
        t("jira.redrafted", { time: new Date().toLocaleTimeString() })));
    } catch (err) {
      buttons.forEach((b) => { b.disabled = false; });
      send.disabled = !card.token;
      redraft.textContent = t("jira.redraft");
      tree.removeAttribute("aria-busy");
      showError(error, err);
    }
  } }, t("jira.redraft"));
  const skip = el("button", { type: "button", class: "secondary", onclick: () => {
    edits.delete(k);
    act(project, task, "skip", {}, slot, error);
  } }, t("jira.skip"));
  return el("section", { class: "card decision wait jira-card", "aria-label": t("jira.pushTitle") },
    el("h3", {}, t("jira.pushTitle"), " · ", t(`jira.mode.${card.mode}`)),
    el("p", { class: "small muted" }, card.reasons.join(" · ")),
    el("p", { class: "small" }, card.parent ? t("jira.targetParent", { parent: card.parent }) : t("jira.target", { project: card.project })),
    card.week ? el("p", { class: "small" }, t("jira.weekWill", { label: card.week })) : null,
    card.token ? null : el("p", { class: "warn" }, t("jira.noToken")),
    card.errors.length ? el("ul", { class: "warn small" }, card.errors.map((e) => el("li", {}, `${e.ref}: ${e.message}`))) : null,
    tree,
    el("div", { class: "row decide" }, send, redraft, skip));
}

/** One issue of the tree: title editable; sub-tasks can be merged into the one above, split in two or dropped (FR-174). */
function itemRow(cfg, card, state, item, i, draw) {
  const key = card.keys[item.ref];
  const sub = item.kind === "SUBTASK";
  const title = el("input", { value: item.title, class: "grow", disabled: Boolean(key), "aria-label": t("jira.title"),
    oninput: () => { item.title = title.value; } });
  const prev = state.items[i - 1];
  const tools = key ? [jiraChip(cfg, key)] : [
    sub && prev?.kind === "SUBTASK" && !card.keys[prev.ref] ? el("button", { type: "button", class: "link", title: t("jira.mergeHint"), onclick: () => {
      prev.refs = [...new Set([...prev.refs, ...item.refs])];
      prev.description = `${prev.description}\n\n${item.description}`;
      prev.acs = [...new Set([...prev.acs, ...item.acs])];
      prev.dependsOn = [...new Set([...prev.dependsOn, ...item.dependsOn])].filter((d) => !prev.refs.includes(d));
      prev.estimateDays = (prev.estimateDays ?? 0) + (item.estimateDays ?? 0) || null;
      state.items.forEach((x) => { x.dependsOn = [...new Set(x.dependsOn.map((d) => (item.refs.includes(d) ? prev.ref : d)))].filter((d) => d !== x.ref); });
      state.items.splice(i, 1);
      draw();
    } }, t("jira.merge")) : null,
    sub ? el("button", { type: "button", class: "link", onclick: () => {
      const n = state.items.filter((x) => x.ref.startsWith(`${item.ref}.`)).length + 2;
      state.items.splice(i + 1, 0, { ...item, ref: `${item.ref}.${n}`, refs: [`${item.ref}.${n}`], title: `${item.title} (${n})`, src: null,
        acs: [...item.acs], dependsOn: [...item.dependsOn], labels: [] });
      draw();
    } }, t("jira.split")) : null,
    item.kind === "PARENT" || item.kind === "EPIC" ? null : el("button", { type: "button", class: "link danger", onclick: () => {
      state.items.splice(i, 1);
      state.items.forEach((x) => { x.dependsOn = x.dependsOn.filter((d) => !item.refs.includes(d)); });
      draw();
    } }, t("jira.drop"))];
  const meta = [item.issueType, item.components.join(", "), item.acs.join(", "),
    item.estimateDays ? t("jira.days", { n: item.estimateDays }) : "", item.dependsOn.length ? t("jira.after", { ids: item.dependsOn.join(", ") }) : ""]
    .filter(Boolean).join(" · ");
  const desc = !key && item.kind !== "EXISTING" ? el("details", { class: "small" },
    el("summary", {}, t("jira.editDesc")),
    el("textarea", { rows: 8, value: item.description, oninput: (e) => { item.description = e.target.value; } })) : null;
  return el("li", { class: `jira-item ${item.kind.toLowerCase()}` },
    el("div", { class: "row" }, el("small", { class: "muted" }, item.refs.join("+")), title, tools),
    el("div", { class: "small muted" }, item.kind === "EXISTING" ? t("jira.existing") : KIND[item.kind] ? `${KIND[item.kind]} · ${meta}` : meta),
    desc);
}

function updateCard(cfg, project, task, card, slot, error, conflicts = [], choices = {}) {
  const picked = new Set(card.updates.map((u) => u.ref));
  const rows = card.updates.map((u) => el("li", {},
    el("label", { class: "check" }, el("input", { type: "checkbox", checked: true, onchange: (e) => (e.target.checked ? picked.add(u.ref) : picked.delete(u.ref)) }),
      " ", el("strong", {}, t(`jira.op.${u.op}`)), " ", u.ref, " · ", u.op === "comment" ? u.description : u.title, " ", jiraChip(cfg, u.key))));
  const compare = conflicts.map((c) => el("div", { class: "jira-conflict" },
    el("p", {}, el("strong", {}, t("jira.conflict", { key: c.key, ref: c.ref }))),
    el("div", { class: "row" }, el("pre", { class: "grow small" }, `${t("jira.onJira")}\n\n${c.jira}`),
      el("pre", { class: "grow small" }, `${t("jira.inDevmap")}\n\n${c.devmap}`)),
    el("div", { class: "row" }, ["jira", "devmap", "skip"].map((v) => el("label", { class: "check small" },
      el("input", { type: "radio", name: `c-${c.ref}`, value: v, onchange: () => { choices[c.ref] = v; } }), " ", t(`jira.keep.${v}`))))));
  const go = el("button", { type: "button", class: "primary", disabled: !card.token, onclick: async () => {
    go.disabled = true;
    try {
      const r = await api(`${taskBase(project, task.id)}/update`, { method: "POST", body: { selected: [...picked], choices } });
      if (r.queued) {
        showError(error, new Error(t("jira.queued")));
      }
      fill(slot, r.conflicts.length && r.card.state === "update" ? updateCard(cfg, project, task, r.card, slot, error, r.conflicts, choices)
        : render(cfg, project, task, r.card, slot, error));
    } catch (err) {
      go.disabled = false;
      showError(error, err);
    }
  } }, t("jira.update"));
  return el("section", { class: "card decision wait jira-card", "aria-label": t("jira.updateTitle") },
    el("h3", {}, t("jira.updateTitle"), " ", jiraChip(cfg, card.top)),
    el("p", { class: "muted small" }, t("jira.updateHint")),
    card.token ? null : el("p", { class: "warn" }, t("jira.noToken")),
    el("ul", { class: "jira-updates" }, rows), compare,
    el("div", { class: "row decide" }, go,
      el("button", { type: "button", class: "secondary", title: t("jira.muteHint"), onclick: () => act(project, task, "mute", {}, slot, error) },
        t("jira.mute"))));
}

async function act(project, task, what, body, slot, error) {
  try {
    await api(`${taskBase(project, task.id)}/${what}`, { method: "POST", body });
    rerender();
  } catch (err) {
    showError(error, err);
  }
}

// ------------------------------------------------------------------ config tab

const HANDLED = ["project", "issuetype", "summary", "description", "reporter", "labels", "components", "assignee", "parent", "timetracking"];
const ISSUE_KEYS = ["FEAT", "MAINT", "BUG", "TASK_ITEM", "LARGE"];
const STATUSES = ["new", "analysis", "wait_approval", "ready", "implement", "verify", "wait_confirm", "done"];

/** FR-161 → FR-169: the Jira section of "Cấu hình dự án", one fieldset per part. */
export async function renderJiraConfig(target, project, repos) {
  let status = await api(`${base(project)}/jira`);
  const box = el("div");
  const state = el("small", { class: "muted" });
  const draw = () => {
    state.textContent = status.config.enabled ? t("jira.on") : t("jira.off");
    fill(box, form(project, repos, status, (s) => {
      status = s;
      draw();
    }));
  };
  draw();
  target.replaceChildren(el("details", { class: "form jira-config", open: status.config.enabled },
    el("summary", {}, el("strong", {}, "Jira"), " ", state), box));
}

function form(project, repos, status, redraw) {
  const c = structuredClone(status.config);
  const out = el("div");
  const input = (value, attrs = {}) => el("input", { value: value ?? "", ...attrs });
  const sel = (value, options, attrs = {}) => el("select", attrs, options.map(([v, label]) => el("option", { value: v, selected: v === value }, label ?? v)));
  const field = (label, control, hint) => el("label", {}, el("span", {}, label), control, hint ? el("small", { class: "muted" }, hint) : null);

  const enabled = el("input", { type: "checkbox", checked: c.enabled });
  const type = sel(c.type, [["cloud", "Jira Cloud"], ["server", "Jira Server / Data Center"]]);
  const url = input(c.url, { placeholder: "https://congty.atlassian.net" });
  const user = input(status.user, { placeholder: "email@congty.vn" });
  const token = el("input", { type: "password", autocomplete: "new-password", placeholder: status.token ? t("jira.tokenSaved") : "" });
  const checkOut = el("span", { class: "small" });
  const read = () => ({
    ...c,
    enabled: enabled.checked, type: type.value, url: url.value.trim(), projectKey: projectSel.value,
    issueTypes: Object.fromEntries(ISSUE_KEYS.map((k) => [k, typeSel[k].value])),
    components: Object.fromEntries(repos.map((r) => [r, compSel[r].value]).filter(([, v]) => v)),
    riskLabels: Object.fromEntries(Object.entries(riskIn).map(([k, i]) => [k, i.value.trim()])),
    titlePrefix: prefix.value.trim(), assignee: assignee.value.trim(), estimateField: estimate.value.trim(), epicLinkField: epicLink.value.trim(),
    requiredDefaults: Object.fromEntries(Object.entries(reqIn).map(([k, i]) => [k, i.value.trim()]).filter(([, v]) => v)),
    split: { minRepos: +minRepos.value, minItems: +minItems.value, maxEstimateDays: +maxDays.value, epicMinServices: +epicMin.value },
    pushAfter: pushAfter.value,
    weekLabel: { enabled: weekOn.checked, format: weekFmt.value.trim(), applyTo: applyTo.value, onUpdate: onUpdate.value },
    options: { aiTitles: aiTitles.checked, addPrLink: prLink.checked, statusHint: hintOn.checked },
    statusHints: Object.fromEntries(STATUSES.map((s) => [s, hintIn[s].value.trim()]))
  });
  const msg = el("div");
  const run = (fn, where = msg) => async () => {
    showError(msg, null);
    try {
      await fn();
    } catch (err) {
      showError(where, err);
    }
  };
  const check = run(async () => {
    checkOut.replaceChildren("…");
    if (token.value.trim()) {
      await api(`${base(project)}/jira/token`, { method: "POST", body: { user: user.value.trim(), token: token.value.trim() } });
    }
    const r = await api(`${base(project)}/jira/check`, { method: "POST", body: { url: url.value.trim(), user: user.value.trim(), token: "" } });
    type.value = r.type;
    checkOut.replaceChildren(el("span", { class: "ok" }, t("jira.connected", { account: r.account, type: r.type === "cloud" ? "Cloud" : "Server/DC" })));
  }, checkOut);
  const removeToken = run(async () => redraw(await api(`${base(project)}/jira/token`, { method: "DELETE" })));

  const projectSel = sel(c.projectKey, [[c.projectKey, c.projectKey || "–"]]);
  const loadProjects = run(async () => {
    const list = await api(`${base(project)}/jira/projects`, { method: "POST", body: read() });
    fill(projectSel, el("option", { value: "" }, "–"), list.map((p) => el("option", { value: p.id, selected: p.id === c.projectKey }, `${p.id} – ${p.label}`)));
  });
  const refresh = run(async () => redraw(await api(`${base(project)}/jira/meta`, { method: "POST", body: read() })));
  const types = (status.meta?.types ?? []).map((x) => x.name);
  const typeSel = Object.fromEntries(ISSUE_KEYS.map((k) => [k, types.length
    ? sel(c.issueTypes[k], [["", "–"], ...types.map((n) => [n]), ...(types.includes(c.issueTypes[k]) || !c.issueTypes[k] ? [] : [[c.issueTypes[k], `${c.issueTypes[k]} ⚠`]])])
    : input(c.issueTypes[k])]));
  const comps = status.meta?.components ?? [];
  const compSel = Object.fromEntries(repos.map((r) => [r, comps.length
    ? sel(c.components[r] ?? "", [["", t("jira.noComponent")], ...comps.map((n) => [n])]) : input(c.components[r] ?? "")]));
  const riskIn = Object.fromEntries(Object.entries(c.riskLabels).map(([k, v]) => [k, input(v, { class: "short" })]));
  const assignee = input(c.assignee, { placeholder: "me" });
  const prefix = input(c.titlePrefix, { class: "short", placeholder: "[BE]" });
  const estimate = input(c.estimateField, { placeholder: "timetracking / customfield_10016" });
  const epicLink = input(c.epicLinkField, { placeholder: status.meta?.epicLinkField ?? "customfield_10008" });
  const required = [];
  (status.meta?.types ?? []).filter((x) => Object.values(c.issueTypes).includes(x.name)).forEach((x) => x.fields
    .filter((f) => f.required && !f.hasDefault && !HANDLED.includes(f.id) && f.id !== c.estimateField && f.id !== status.meta.epicLinkField
      && f.id !== status.meta.epicNameField && !required.some((r) => r.id === f.id))
    .forEach((f) => required.push(f)));
  const reqIn = Object.fromEntries(required.map((f) => [f.id, f.allowed.length
    ? sel(c.requiredDefaults[f.id] ?? "", [["", "–"], ...f.allowed.map((a) => [a.label])]) : input(c.requiredDefaults[f.id] ?? "")]));
  const num = (v, step = 1) => el("input", { type: "number", min: step < 1 ? 0.5 : 1, step, value: v, class: "short" });
  const minRepos = num(c.split.minRepos);
  const minItems = num(c.split.minItems);
  const maxDays = num(c.split.maxEstimateDays, 0.5);
  const epicMin = num(c.split.epicMinServices);
  const pushAfter = sel(c.pushAfter, [["analysis", t("jira.afterAnalysis")], ["approval", t("jira.afterApproval")]]);
  const weekOn = el("input", { type: "checkbox", checked: c.weekLabel.enabled });
  const weekFmt = input(c.weekLabel.format, { class: "short" });
  const weekPreview = el("small", { class: "muted" });
  const preview = async () => {
    const w = await api(`${base(project)}/jira/week?format=${encodeURIComponent(weekFmt.value)}`).catch(() => null);
    weekPreview.replaceChildren(!w ? "" : w.problems.length ? el("span", { class: "danger" }, w.problems.join("; ")) : t("jira.weekPreview", { label: w.label }));
  };
  weekFmt.addEventListener("input", preview);
  preview();
  const applyTo = sel(c.weekLabel.applyTo, [["all", t("jira.applyAll")], ["parent_only", t("jira.applyParent")]]);
  const onUpdate = sel(c.weekLabel.onUpdate, [["keep", t("jira.weekKeep")], ["add_current", t("jira.weekAdd")]]);
  const aiTitles = el("input", { type: "checkbox", checked: c.options.aiTitles });
  const prLink = el("input", { type: "checkbox", checked: c.options.addPrLink });
  const hintOn = el("input", { type: "checkbox", checked: c.options.statusHint });
  const hintIn = Object.fromEntries(STATUSES.map((s) => [s, input(c.statusHints[s] ?? "", { class: "short" })]));
  const testOut = el("span", { class: "small" });
  const save = run(async () => {
    redraw(await api(`${base(project)}/jira`, { method: "PUT", body: read() }));
  });
  const testPush = run(async () => {
    const r = await api(`${base(project)}/jira/test-push`, { method: "POST" });
    testOut.replaceChildren(el("a", { href: r.url, target: "_blank", rel: "noopener" }, r.key), " ", t("jira.testHint"));
  });
  const check2 = (label, box, hint) => el("label", { class: "check" }, box, " ", el("span", {}, label), hint ? el("small", { class: "muted" }, ` ${hint}`) : null);

  fill(out,
    check2(t("jira.enable"), enabled, t("jira.enableHint")),
    el("fieldset", {}, el("legend", {}, t("jira.connection")),
      field(t("jira.type"), type, t("jira.typeHint")), field("Jira URL", url),
      field(t("jira.user"), user, t("jira.userHint")),
      field("Token", el("div", { class: "row" }, token, status.token ? el("span", { class: "ok small" }, t("jira.tokenSaved")) : el("span", { class: "warn small" }, t("jira.noTokenHere")),
        status.token ? el("button", { type: "button", class: "link danger", onclick: removeToken }, t("remove")) : null), t("jira.tokenHint")),
      el("div", { class: "row" }, el("button", { type: "button", class: "secondary", onclick: check }, t("jira.check")), checkOut)),
    el("fieldset", {}, el("legend", {}, t("jira.project")),
      el("div", { class: "row" }, projectSel, el("button", { type: "button", class: "link", onclick: loadProjects }, t("jira.loadProjects")),
        el("button", { type: "button", class: "link", onclick: refresh }, t("jira.refreshMeta"))),
      el("small", { class: "muted" }, status.meta ? t("jira.metaAt", { key: status.meta.projectKey, at: status.meta.at, n: status.meta.types.length, c: status.meta.components.length })
        : t("jira.noMeta"))),
    el("fieldset", {}, el("legend", {}, t("jira.typesMap")), ISSUE_KEYS.map((k) => field(t(`jira.key.${k}`), typeSel[k]))),
    el("fieldset", {}, el("legend", {}, t("jira.fieldsMap")),
      el("table", { class: "small" }, el("tbody", {}, repos.map((r) => el("tr", {}, el("td", {}, r), el("td", {}, compSel[r]))))),
      el("div", { class: "row" }, Object.entries(riskIn).map(([k, i]) => field(t(`risk.${k}`), i))),
      field(t("jira.titlePrefix"), prefix, t("jira.titlePrefixHint")),
      field(t("jira.assignee"), assignee, t("jira.assigneeHint")),
      field(t("jira.estimate"), estimate, t("jira.estimateHint")),
      c.type === "server" ? field("Epic Link", epicLink, t("jira.epicLinkHint")) : null,
      required.length ? el("div", {}, el("strong", { class: "small" }, t("jira.required")),
        required.map((f) => field(`${f.name} (${f.id})`, reqIn[f.id]))) : null),
    el("fieldset", {}, el("legend", {}, t("jira.split")),
      el("div", { class: "row" }, field(t("jira.minRepos"), minRepos), field(t("jira.minItems"), minItems), field(t("jira.maxDays"), maxDays),
        field(t("jira.epicMin"), epicMin)),
      field(t("jira.pushAfter"), pushAfter)),
    el("fieldset", {}, el("legend", {}, t("jira.week")),
      check2(t("jira.weekOn"), weekOn), field(t("jira.weekFormat"), weekFmt, t("jira.weekFormatHint", { w: "{w}", ww: "{ww}", yyyy: "{yyyy}" })), weekPreview,
      field(t("jira.applyTo"), applyTo), field(t("jira.onUpdate"), onUpdate)),
    el("fieldset", {}, el("legend", {}, t("jira.options")),
      check2(t("jira.aiTitles"), aiTitles, t("jira.aiTitlesHint")), check2(t("jira.prLink"), prLink, t("jira.prLinkHint")),
      check2(t("jira.hintOn"), hintOn),
      el("details", { class: "small" }, el("summary", {}, t("jira.hintTable")),
        el("table", {}, el("tbody", {}, STATUSES.map((s) => el("tr", {}, el("td", {}, t(`status.${s}`)), el("td", {}, hintIn[s]))))))),
    msg,
    status.problems.length ? el("ul", { class: "warn small" }, status.problems.map((p) => el("li", {}, p))) : null,
    el("div", { class: "row" }, el("button", { type: "button", class: "primary", onclick: save }, t("save")),
      c.enabled && status.token ? el("button", { type: "button", class: "secondary", onclick: testPush }, t("jira.testPush")) : null, testOut));
  return out;
}
