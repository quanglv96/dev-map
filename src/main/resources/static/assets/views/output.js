// BR-42: what a ticket without code delivers: the documents of output/, every version of them.
import { t } from "../i18n.js";
import { api, el, fill, markdown, showError } from "../lib.js";
import { suggestionList } from "./knowledge.js";

const picked = new Map(); // project/ticket → { name, version } the PMO is reading; version 0 = the newest

/** outputs: [{ name, title, versions }]; url: the ticket's outputs in the API. Fills box and answers when the text is there. */
export async function renderOutputs(box, key, url, outputs, { project, repos = [], suggestions = [], reload } = {}) {
  const context = { project, repos, suggestions, reload };
  if (!outputs.length) {
    fill(box, el("p", { class: "muted" }, t("output.none")));
    return;
  }
  const now = picked.get(key);
  const file = outputs.find((o) => o.name === now?.name) ?? outputs[0];
  const version = now?.name === file.name && now.version <= file.versions ? now.version : 0;
  const show = (name, v) => {
    picked.set(key, { name, version: v });
    renderOutputs(box, key, url, outputs, context);
  };
  const body = el("div", { class: "output-body" });
  const said = el("span", { class: "small" });
  const target = el("select", { "aria-label": t("output.exportTo") }, repos.map((r) => el("option", { value: r }, r)));
  const exportNow = async (event) => {
    const button = event.currentTarget;
    button.disabled = true;
    try {
      const done = await api(`${url}/${encodeURIComponent(file.name)}/export`, { method: "POST", body: { repo: target.value } });
      fill(said, t("output.exported", done));
    } catch (err) {
      showError(said, err);
    } finally {
      button.disabled = false;
    }
  };
  fill(box, el("div", { class: "row wrap" },
    el("select", { "aria-label": t("output.file"), class: "grow", onchange: (e) => show(e.target.value, 0) },
      outputs.map((o) => el("option", { value: o.name, selected: o === file }, `${o.title} (${o.name})`))),
    el("select", { "aria-label": t("output.version"), onchange: (e) => show(file.name, Number(e.target.value)) },
      Array.from({ length: file.versions }, (_, i) => file.versions - i).map((v, i) =>
        el("option", { value: i ? v : 0, selected: (version || file.versions) === v }, `v${v}${i ? "" : ` · ${t("output.newest")}`}`)))),
  repos.length && !version ? el("div", { class: "row wrap" }, target,
    el("button", { type: "button", class: "secondary small", title: t("output.exportHint"), onclick: exportNow }, t("output.export")), said) : null,
  suggestions.length ? el("details", {}, el("summary", {}, `${t("know.suggestions")} (${suggestions.length})`),
    suggestionList(project, suggestions, reload)) : null,
  body);
  try {
    const text = await api(`${url}/${encodeURIComponent(file.name)}?version=${version}`);
    fill(body, version ? el("p", { class: "note" }, t("output.old", { n: version })) : null, markdown(text.content));
  } catch (err) {
    showError(body, err);
  }
}
