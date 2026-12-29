// brief.md (analysis.md of an older ticket) as the PMO reads it at both gates: the whole page the first time, only what changed since the
// version approved last after that (BR-25). A version that comes while it is open never replaces it by itself (BR-19).
import { t } from "../i18n.js";
import { actionButton, api, el, fill, markdown } from "../lib.js";
import { changedSections, plain } from "../docview.js";

const base = (project, id) => `/api/projects/${encodeURIComponent(project)}/tasks/${encodeURIComponent(id)}`;

let reading = null; // the open dialog: { project, id, doc, version, content, dialog, body, news, buttons }

/** Marks the lines of box that were not in the version before, and lists what was dropped. s: one of changedSections(). */
export function markChanged(box, s) {
  if (!box) {
    return;
  }
  box.querySelectorAll("tbody tr").forEach((tr) => {
    const heads = [...tr.closest("table").querySelectorAll("th")].map((h) => plain(h.textContent));
    const key = plain([...tr.cells].filter((_, i) => heads[i] !== "test").map((c) => c.textContent).join(""));
    if (belongs(tr, s) && key && !s.had.has(key)) {
      tr.classList.add("changed");
    }
  });
  box.querySelectorAll("li, p").forEach((n) => {
    const own = [...n.childNodes].filter((c) => !["UL", "OL"].includes(c.nodeName)).map((c) => c.textContent).join("");
    if (belongs(n, s) && !n.closest(".gone, .new-version") && own.split("\n").map(plain).some((k) => k && !s.had.has(k))) {
      n.classList.add("changed");
    }
  });
}

/** In a page with every section, only the nodes between this heading and the next one. */
function belongs(node, s) {
  const md = node.closest(".md");
  let top = node;
  while (top.parentElement && top.parentElement !== md) {
    top = top.parentElement;
  }
  while (top && top.nodeName !== "H2") {
    top = top.previousElementSibling;
  }
  return !top || plain(top.textContent) === plain(s.title);
}

/** The document; before: the text it is compared with, "" = nothing to compare. */
export function briefView(content, before = "") {
  const parts = before ? changedSections(before, content) : [];
  if (!parts.length) {
    return markdown(content || "–");
  }
  if (!parts.some((s) => s.changed)) {
    return [el("p", { class: "note" }, t("brief.same")), markdown(content)];
  }
  return parts.map((s) => {
    const text = markdown(s.text || "");
    if (!s.changed) {
      return el("details", { class: "same" }, el("summary", {}, s.title, el("small", { class: "muted" }, ` · ${t("brief.unchanged")}`)), text);
    }
    markChanged(text, s);
    return el("section", { class: "changed-section" }, el("h3", {}, s.title, " ", el("span", { class: "label wait" }, t("brief.changed"))), text,
      s.gone.length ? el("div", { class: "gone small" }, t("brief.gone"), el("ul", {}, s.gone.map((l) => el("li", {}, el("del", {}, l))))) : null);
  });
}

const readDoc = (r) => api(`${base(r.project, r.id)}/doc?name=${encodeURIComponent(r.doc)}`);

/**
 * approved: version the PMO approved last, null before the first approval. decide: [{ label, cls, run }], the buttons of the gate; run
 * works on what is on screen, so they are off while a newer version waits to be read.
 */
export async function openBrief({ project, id, doc, approved, title, note, decide, links }) {
  reading?.dialog.close();
  const r = { project, id, doc };
  const d = await readDoc(r);
  const before = approved && approved < d.versions
    ? (await api(`${base(project, id)}/doc/version?name=${encodeURIComponent(doc)}&n=${approved}`)).content : "";
  const error = el("div", { role: "alert" });
  const close = () => r.dialog.close();
  r.version = d.versions;
  r.content = d.content;
  r.news = el("div", { role: "status" });
  r.body = el("div", { class: "proposal-body" });
  r.buttons = decide.map((b) => actionButton(b.label, b.cls, async () => {
    close();
    await b.run();
  }, error));
  r.dialog = el("dialog", { class: "proposal-dialog", "aria-label": title },
    el("div", { class: "row" }, el("h3", { class: "grow" }, `${title} · ${id}`),
      el("button", { type: "button", class: "link", "aria-label": t("away.close"), onclick: close }, "✕")),
    note ? el("p", { class: "muted small" }, note) : null, r.news, r.body, el("div", { class: "row" }, links),
    r.buttons.length ? el("div", { class: "row decide" }, r.buttons) : null, error);
  fill(r.body, before ? el("p", { class: "muted small" }, t("brief.since", { n: approved })) : null, briefView(d.content, before));
  r.dialog.addEventListener("close", () => {
    r.dialog.remove();
    if (reading === r) {
      reading = null;
    }
  });
  reading = r;
  document.body.append(r.dialog);
  r.dialog.showModal();
}

/** The ticket's page was read again: version of its document now, and whether it still waits for this decision. */
export function briefNews(id, version, waiting) {
  const r = reading;
  if (!r || r.id !== id) {
    return;
  }
  const newer = version > r.version;
  r.buttons.forEach((b) => {
    b.disabled = newer || !waiting;
  });
  if (!newer) {
    fill(r.news, waiting || !r.buttons.length ? null : el("p", { class: "warn" }, t("brief.moved")));
    return;
  }
  fill(r.news, el("p", { class: "card note new-version" }, t("brief.newVersion"), " ",
    actionButton(t("brief.seeChanges"), "link", async () => {
      const d = await readDoc(r);
      fill(r.body, el("p", { class: "muted small" }, t("brief.since", { n: r.version })), briefView(d.content, r.content));
      r.version = d.versions;
      r.content = d.content;
      r.body.scrollTop = 0;
      briefNews(id, d.versions, waiting);
    }, null)));
}
