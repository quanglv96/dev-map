// BR-43 → BR-45: what of the project was read, its documents, and the changes SA proposes (Làm / Để sau / Bỏ).
import { t } from "../i18n.js";
import { api, el, fill, markdown, showError } from "../lib.js";

const STATES = ["new", "later", "done", "dropped"];

/** BR-45: one card per proposal; do makes a ticket, which opens. */
export function suggestionList(url, all, onChanged) {
  return all.slice().sort((a, b) => STATES.indexOf(a.status) - STATES.indexOf(b.status)).map((s) => {
    const error = el("div");
    const act = (action) => async (event) => {
      const buttons = event.currentTarget.parentElement.querySelectorAll("button");
      buttons.forEach((b) => (b.disabled = true));
      try {
        const { task } = await api(`${url}/knowledge/suggestions/${encodeURIComponent(s.id)}`, { method: "POST", body: { action } });
        if (task) {
          location.hash = `task=${encodeURIComponent(task.id)}`;
        } else {
          onChanged();
        }
      } catch (err) {
        buttons.forEach((b) => (b.disabled = false));
        showError(error, err);
      }
    };
    const button = (action, cls) => el("button", { type: "button", class: cls, onclick: act(action) }, t(`sug.${action}`));
    const open = s.status === "new" || s.status === "later";
    const row = (key, value) => [el("dt", {}, t(key)), el("dd", {}, value)];
    return el("section", { class: `card suggestion ${open ? "" : "muted"}` },
      el("h4", {}, `${s.id} · ${s.title}`, " ", el("small", { class: "muted" }, t(`sug.state.${s.status}`))),
      el("dl", { class: "kv" }, row("sug.problem", s.problem),
        row("sug.evidence", s.evidence.map((e) => el("div", {}, el("code", {}, e)))),
        row("sug.benefit", s.benefit), row("sug.risk", s.risk), row("sug.size", s.size),
        row("sug.source", el("a", { href: `#task=${encodeURIComponent(s.source)}` }, s.source))),
      error,
      open ? el("div", { class: "row" }, button("do", "primary small"), s.status === "new" ? button("later", "secondary small") : null,
        button("drop", "secondary small")) : null,
      s.ticket ? el("a", { href: `#task=${encodeURIComponent(s.ticket)}` }, s.ticket) : null);
  });
}

export async function renderKnowledge(mid, right, url, reload) {
  fill(right);
  let data;
  try {
    data = await api(`${url}/knowledge`);
  } catch (err) {
    showError(mid, err);
    return;
  }
  const error = el("div");
  const start = (risk, title, request) => async (event) => {
    const button = event.currentTarget;
    button.disabled = true;
    try {
      const { task } = await api(`${url}/tasks`, { method: "POST", body: { type: "MAINT", title, request, risk, analyze: true } });
      location.hash = `task=${encodeURIComponent(task.id)}`;
    } catch (err) {
      button.disabled = false;
      showError(error, err);
    }
  };
  const reader = el("div");
  const read = (name) => async () => {
    try {
      const { content } = await api(`${url}/knowledge/docs/${encodeURIComponent(name)}`);
      fill(reader, el("section", { class: "card output-body" }, markdown(content)));
      reader.scrollIntoView({ block: "nearest" });
    } catch (err) {
      showError(reader, err);
    }
  };
  const left = data.repos.flatMap((r) => r.modules.filter((m) => m.unread.length));
  const seen = data.repos.some((r) => r.read);
  fill(mid,
    el("div", { class: "row wrap" }, el("h2", { class: "grow" }, t("knowledge")),
      el("button", { type: "button", class: "secondary small", disabled: data.repos.length > 0 && !left.length,
        onclick: start("SCAN", t("know.scanTitle"), t("know.scanRequest")) }, t(seen ? "know.scanMore" : "know.scan")),
      el("button", { type: "button", class: "secondary small", onclick: start("DOC", t("know.docTitle"), t("know.docRequest")) },
        t("know.write"))),
    error,
    el("h3", {}, t("know.docs")),
    data.docs.length ? el("ul", {}, data.docs.map((d) => el("li", {},
      el("button", { type: "button", class: "link", onclick: read(d.name) }, d.title), " ",
      el("small", { class: "muted" }, `${d.name} · ${d.at} · `, el("a", { href: `#task=${encodeURIComponent(d.ticket)}` }, d.ticket)))))
      : el("p", { class: "muted" }, t("know.noDocs")),
    reader,
    el("h3", {}, t("know.suggestions")),
    data.suggestions.length ? suggestionList(url, data.suggestions, reload) : el("p", { class: "muted" }, t("know.noSuggestions")),
    el("h3", {}, t("know.coverage")),
    el("p", { class: "muted small" }, t("know.coverageHint")),
    data.repos.length ? data.repos.map((r) => el("details", { class: "card" },
      el("summary", {}, el("strong", {}, r.repo), ` @${r.commit.slice(0, 10)} · `, t("know.read", { n: r.read, all: r.files })),
      el("ul", {}, r.modules.map((m) => el("li", {}, el("code", {}, m.dir), ` · ${t(`know.state.${m.state}`)}`,
        m.unread.length && m.state !== "new" ? `: ${m.unread.map((f) => f.split("/").pop()).join(", ")}` : "",
        m.summary ? el("div", { class: "small muted" }, m.summary) : null)))))
      : el("p", { class: "muted" }, t("know.noIndex")));
}
