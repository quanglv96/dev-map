// "Cấu hình dự án": repos, base branches, services, ticket code rules, branch patterns, secret masking (FR-02 → FR-04).
import { t } from "../i18n.js";
import { api, el, settingsNav, showError } from "../lib.js";
import { renderSyncSettings } from "../sync.js";
import { renderJiraConfig } from "./jira.js";

function serviceRow(s = { name: "", path: "", kind: "" }) {
  const row = el("tr", { class: "service" },
    el("td", {}, el("input", { name: "sName", value: s.name, required: true })),
    el("td", {}, el("input", { name: "sPath", value: s.path })),
    el("td", {}, el("input", { name: "sKind", value: s.kind, class: "short" })),
    el("td", {}, el("button", { type: "button", class: "link danger", onclick: () => row.remove() }, t("remove"))));
  return row;
}

function repoCard(r = { path: "", baseBranch: "main", services: [] }) {
  const body = el("tbody", {}, r.services.map((s) => serviceRow(s)));
  const error = el("div");
  const pathInput = el("input", { name: "rPath", value: r.path ?? "", placeholder: t("repoPath"), required: true });
  const detect = async () => {
    try {
      const services = await api(`/api/services/detect?path=${encodeURIComponent(pathInput.value.trim())}`);
      body.replaceChildren(...services.map((s) => serviceRow(s)));
      showError(error, null);
    } catch (err) {
      showError(error, err);
    }
  };
  // remote/name travel with the card: config.yml keeps them, the path is this machine's own (FR-51)
  const card = el("fieldset", { class: "repo", "data-remote": r.remote ?? "", "data-name": r.name ?? "" },
    el("div", { class: "row" }, pathInput,
      el("input", { name: "rBranch", value: r.baseBranch, placeholder: t("baseBranch"), required: true, class: "short" }),
      el("button", { type: "button", class: "link danger", title: t("removeFromDevmapHint"), onclick: () => card.remove() },
        t("removeFromDevmap"))),
    el("table", {},
      el("thead", {}, el("tr", {}, el("th", {}, t("services")), el("th", {}, t("servicePath")), el("th", {}, t("kind")), el("th"))),
      body),
    el("div", { class: "row" },
      el("button", { type: "button", class: "link", onclick: detect }, t("detectServices")),
      el("button", { type: "button", class: "link", onclick: () => body.append(serviceRow()) }, t("addService"))),
    error);
  return card;
}

function readRepo(card) {
  const path = card.querySelector("[name=rPath]").value.trim();
  return {
    name: card.dataset.name || path.replace(/[\\/]+$/, "").split(/[\\/]/).pop(),
    remote: card.dataset.remote || null,
    path,
    baseBranch: card.querySelector("[name=rBranch]").value.trim(),
    services: [...card.querySelectorAll("tr.service")].map((tr) => ({
      name: tr.querySelector("[name=sName]").value.trim(),
      path: tr.querySelector("[name=sPath]").value.trim(),
      kind: tr.querySelector("[name=sKind]").value.trim()
    }))
  };
}

const lines = (text) => text.split("\n").map((s) => s.trim()).filter(Boolean);

/** D-70: folders outside the project's repos the agents may read (never write), kept on this machine only. */
async function renderReferences(target, name) {
  const url = `/api/projects/${encodeURIComponent(name)}/references`;
  const area = el("textarea", { rows: 3, value: (await api(url)).paths.join("\n"), placeholder: "D:/projects/fb-crawler" });
  const status = el("div");
  const pick = async () => {
    try {
      const picked = (await api("/api/folders/pick", { method: "POST" })).path;
      if (picked) area.value = [...lines(area.value), picked].join("\n");
    } catch (err) {
      showError(status, err);
    }
  };
  const save = async () => {
    try {
      area.value = (await api(url, { method: "PUT", body: { paths: lines(area.value) } })).paths.join("\n");
      status.replaceChildren(el("p", { class: "ok" }, t("saved")));
    } catch (err) {
      showError(status, err);
    }
  };
  target.replaceChildren(el("fieldset", { class: "form" }, el("legend", {}, t("references")),
    el("small", { class: "muted" }, t("referencesHint")), area,
    el("div", { class: "row" },
      el("button", { type: "button", class: "link", onclick: pick }, t("browse")),
      el("button", { type: "button", class: "primary", onclick: save }, t("save"))),
    status));
}

const num = (n) => Number(n).toLocaleString();
const pct = (r) => `${Math.round(r * 100)}%`;

function rowsTable(title, rows) {
  return el("table", { class: "small" },
    el("caption", {}, title),
    el("thead", {}, el("tr", {}, ["", t("tokens.calls"), t("tokens.total"), t("tokens.output"), t("tokens.cache"), "USD"]
      .map((h) => el("th", {}, h)))),
    el("tbody", {}, rows.map((r) => el("tr", {}, [r.key, r.calls, num(r.input + r.output + r.cacheRead + r.cacheWrite), num(r.output),
      pct(r.cacheHit), r.costUsd.toFixed(2)].map((v) => el("td", {}, String(v)))))));
}

/** FR-132: where the agents' tokens go, per ticket, step, role and model; the 10 heaviest input components; cache hit rate. */
async function renderTokens(target, name) {
  const ticket = el("input", { placeholder: t("tokens.ticket"), class: "short" });
  const since = el("input", { type: "date" });
  const out = el("div");
  const load = async () => {
    try {
      const q = new URLSearchParams({ ticket: ticket.value.trim(), since: since.value });
      const r = await api(`/api/projects/${encodeURIComponent(name)}/tokens?${q}`);
      const x = r.total;
      out.replaceChildren(
        el("p", {}, t("tokens.summary", { calls: x.calls, total: num(x.input + x.output + x.cacheRead + x.cacheWrite),
          cache: pct(x.cacheHit), usd: x.costUsd.toFixed(2) })),
        rowsTable(t("tokens.byTicket"), r.byTicket), rowsTable(t("tokens.byStep"), r.byStep),
        rowsTable(t("tokens.byRole"), r.byRole), rowsTable(t("tokens.byModel"), r.byModel),
        el("table", { class: "small" }, el("caption", {}, t("tokens.top")),
          el("tbody", {}, r.topParts.map((p) => el("tr", {}, el("td", {}, p.name), el("td", {}, num(p.tokens)),
            el("td", {}, `${p.calls} ${t("tokens.calls")}`))))));
    } catch (err) {
      showError(out, err);
    }
  };
  target.replaceChildren(el("fieldset", { class: "form" }, el("legend", {}, t("tokens.title")),
    el("small", { class: "muted" }, t("tokens.hint")),
    el("div", { class: "row" }, ticket, since, el("button", { type: "button", class: "primary", onclick: load }, t("tokens.load"))),
    out));
  await load();
}

/** Renders the form into target; onSaved(project) is called with the saved project. */
export function renderConfig(target, project, onSaved) {
  const c = project.config;
  const repos = el("div", {}, c.repos.map((r) => repoCard(r)));
  const status = el("div");
  const branchInputs = Object.entries(c.branchPatterns).map(([type, pattern]) =>
    el("label", {}, el("span", {}, type), el("input", { name: `branch-${type}`, value: pattern, required: true })));
  const section = (title, ...children) => el("section", { class: "cfg-card form" }, el("h3", {}, title), children);
  // one form, one Save: every section of the "Project" group goes into config.yml together
  const form = el("form", { class: "settings-block" },
    el("h2", { class: "settings-heading" }, t("cfg.groupMain")),
    section(t("cfg.general"),
      el("label", {}, el("span", {}, t("color")), el("input", { name: "color", type: "color", value: c.color })),
      el("div", { class: "grid2" },
        el("label", {}, el("span", {}, t("ticketCode")),
          el("select", { name: "ticketCode" },
            el("option", { value: "manual", selected: c.ticketCode === "manual" }, t("ticketManual")),
            el("option", { value: "auto", selected: c.ticketCode === "auto" }, t("ticketAuto")))),
        el("label", {}, el("span", {}, t("ticketPattern")),
          el("input", { name: "ticketPattern", value: c.ticketPattern ?? "", placeholder: "^NYX-\\d+$" }))),
      el("label", {}, el("span", {}, t("environments")), el("input", { name: "environments", value: c.environments.join(", ") }))),
    section(t("repos"), repos,
      el("button", { type: "button", class: "link", onclick: () => repos.append(repoCard()) }, t("addRepo"))),
    section(t("branchPatterns"), el("div", { class: "grid2" }, branchInputs)),
    section(t("secrets"),
      el("label", {}, el("span", {}, t("secretPatterns")),
        el("textarea", { name: "secretPatterns", rows: 4, value: c.secrets.patterns.join("\n") })),
      el("label", {}, el("span", {}, t("secretAllow")),
        el("textarea", { name: "secretAllow", rows: 3, value: c.secrets.allow.join("\n") }))),
    section(t("cfg.room"),
      el("label", { class: "check" }, el("input", { name: "pushTests", type: "checkbox", checked: c.room.pushTests }),
        el("span", {}, t("pushTests"))),
      el("small", { class: "muted" }, t("pushTestsHint"))),
    el("div", { class: "settings-save" }, el("button", { type: "submit", class: "primary" }, t("save")),
      el("small", { class: "muted grow" }, t("cfg.saveHint")), status));

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    const data = new FormData(form);
    const config = {
      ...c,
      color: data.get("color"),
      ticketCode: data.get("ticketCode"),
      ticketPattern: data.get("ticketPattern").trim() || null,
      branchPatterns: Object.fromEntries(Object.keys(c.branchPatterns).map((type) => [type, data.get(`branch-${type}`).trim()])),
      environments: data.get("environments").split(",").map((s) => s.trim()).filter(Boolean),
      repos: [...repos.querySelectorAll("fieldset.repo")].map(readRepo),
      secrets: { patterns: lines(data.get("secretPatterns")), allow: lines(data.get("secretAllow")) },
      room: { ...c.room, pushTests: data.get("pushTests") === "on" }
    };
    try {
      const saved = await api(`/api/projects/${encodeURIComponent(project.name)}/config`, { method: "PUT", body: config });
      onSaved(saved);
      status.replaceChildren(el("p", { class: "ok" }, t("saved")));
    } catch (err) {
      showError(status, err);
    }
  });
  const sync = el("div");
  const refs = el("div");
  const tokens = el("div");
  const jira = el("div");
  // each of these saves by itself; the nav title is set here because the parts fill in only when their data arrives
  const part = (title, box) => el("section", { class: "cfg-card", "data-title": title }, box);
  const more = el("div", { class: "settings-block" },
    el("h2", { class: "settings-heading" }, t("cfg.groupMore")),
    part("Jira", jira), part(t("references"), refs), part(t("sync.title"), sync), part(t("tokens.title"), tokens),
    el("section", { class: "cfg-card" }, el("h3", {}, t("cfg.export")),
      el("p", {}, el("a", { href: `/api/projects/${encodeURIComponent(project.name)}/export`, download: `devmap-${project.name}.zip` },
        t("sync.export")), " ", el("small", { class: "muted" }, t("sync.exportHint")))));
  const body = el("div", { class: "settings-body" }, form, more);
  target.replaceChildren(el("h2", {}, t("projectConfig")), el("div", { class: "settings" }, settingsNav(body), body));
  renderSyncSettings(sync, project.name).catch((err) => showError(sync, err));
  renderReferences(refs, project.name).catch((err) => showError(refs, err));
  renderTokens(tokens, project.name).catch((err) => showError(tokens, err));
  renderJiraConfig(jira, project.name, c.repos.map((r) => r.name)).catch((err) => showError(jira, err));
}
