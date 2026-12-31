// Small helpers shared by every page: JSON API calls, DOM building, Markdown, project-colored favicon, browser notifications.
import { marked } from "../vendor/marked.esm.js";
import DOMPurify from "../vendor/purify.es.js";
import { t } from "./i18n.js";

/** Markdown → sanitized DOM; documents are written by agents, so never trust their HTML. */
export function markdown(text) {
  const box = el("div", { class: "md" });
  box.innerHTML = DOMPurify.sanitize(marked.parse(readable(text)));
  return box;
}

/** FR-134: the front matter and the {#id} of section headings are for DevMap and agents, not for the reader. */
export function readable(text) {
  return (text ?? "").replace(/^---\n[\s\S]*?\n---\n+/, "").replace(/^(#{1,6} .*?)\s*\{#[\w-]+\}\s*$/gm, "$1");
}

/** Unified diff with +/- lines colored. */
export function diffView(text) {
  return el("pre", { class: "diff" }, text.split("\n").map((line) => el("span", {
    class: line.startsWith("+") && !line.startsWith("+++") ? "add" : line.startsWith("-") && !line.startsWith("---") ? "del" : ""
  }, line + "\n")));
}

export const STATUSES = ["new", "analysis", "wait_approval", "ready", "implement", "verify", "wait_confirm", "done", "paused", "cancelled"];
export const WAITS_FOR_PMO = ["wait_approval", "wait_confirm"];
/** A closed ticket waits for nobody (BR-11). */
export const isClosed = (task) => task.status === "done" || task.status === "cancelled";

/** BR-03: the pages say which revision of a ticket a click was decided on; see store.js. null = this page shows no summaries. */
let guard = null;
export function guardActions(store) {
  guard = store;
}
const TICKET = /^\/api\/projects\/[^/]+\/tasks\/([^/]+)\//;

function actionHeaders(path, method) {
  if (method === "GET") {
    return {};
  }
  const headers = { "X-DevMap-Op": crypto.randomUUID() };
  const id = TICKET.exec(path)?.[1];
  const revision = id && guard?.revisionFor(decodeURIComponent(id));
  if (revision) {
    headers["X-DevMap-Revision"] = String(revision);
  }
  return headers;
}

/** SD-06: the last thing the PMO asked the server for, for a bug report. */
let lastAction = null;
export const lastActionText = () => lastAction;

/** A refusal because the ticket moved on carries .view, its summary now (already in the store). */
export async function api(path, { method = "GET", body } = {}) {
  if (method !== "GET" && !/^\/api\/self|\/sync\/pull$/.test(path)) { // sync/pull: the page itself asks for it
    lastAction = `${method} ${path.split("?")[0]}`;
  }
  const res = await fetch(path, {
    method,
    headers: { ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...actionHeaders(path, method) },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  if (res.status === 204) {
    return null;
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const err = new Error(data.error || `${res.status} ${res.statusText}`);
    err.internal = isInternal(res.status, data);
    err.at = localTime();
    if (res.status === 409 && data.view) {
      err.view = data.view;
      guard?.put(data.view);
    }
    throw err;
  }
  return data;
}

/** A fault of DevMap, not a refusal in plain words (which says internal: false). */
export const isInternal = (status, data) => status >= 500 && data.internal !== false;

/** "yyyy-MM-dd HH:mm:ss" of this machine, which is the server's too. */
export const localTime = (d = new Date()) => new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 19).replace("T", " ");

/** el("div", {class: "x", onclick: fn}, "text", child) – text is always set as text, never HTML. */
export function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === undefined || v === null || v === false) {
      continue;
    }
    if (k.startsWith("on")) {
      node.addEventListener(k.slice(2), v);
    } else if (k in node && k !== "list") {
      node[k] = v;
    } else {
      node.setAttribute(k, v === true ? "" : v);
    }
  }
  node.append(...children.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false));
  return node;
}

/** replaceChildren with el()'s rules: arrays are flattened, null/false are skipped (native would print "null"). */
export function fill(target, ...children) {
  target.replaceChildren(...children.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false));
}

/** Project-colored icon; dot by work state (same colors as the .work pills) or none. */
const DOT = { sa: "#2563eb", dev: "#7c3aed", verify: "#0891b2", pmo: "#eab308", error: "#dc2626" };

export function setFavicon(color, dot) {
  const mark = DOT[dot] ? `<circle cx="12" cy="12" r="4" fill="${DOT[dot]}" stroke="#fff" stroke-width="1.5"/>` : "";
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 16"><circle cx="7" cy="7" r="6.5" fill="${color}"/>${mark}</svg>`;
  let link = document.querySelector("link[rel=icon]");
  if (!link) {
    link = el("link", { rel: "icon" });
    document.head.append(link);
  }
  link.href = "data:image/svg+xml," + encodeURIComponent(svg);
}

/**
 * Settings page: left nav built from body's .settings-block (group, title in .settings-heading) and their sections (direct or in a .grid2)
 * (link text: data-title, else the first heading). A click scrolls to the section; nothing touches location.hash (the router's).
 */
export function settingsNav(body) {
  const title = (s) => s.dataset.title || s.querySelector("h2, h3, legend")?.textContent || "";
  return el("nav", { class: "settings-nav" }, [...body.querySelectorAll(".settings-block")].map((b) => [
    el("div", { class: "settings-group" }, b.querySelector(".settings-heading")?.textContent ?? ""),
    [...b.querySelectorAll(":scope > section, :scope > .grid2 > section")].map((s) => el("button", { type: "button", class: "settings-link",
      onclick: () => s.scrollIntoView({ behavior: "smooth", block: "start" }) }, title(s)))]));
}

/**
 * BR-20: a button that asks the server for something. It says so at once, nothing else on the page changes until the server confirms; a
 * refusal brings the button back with the reason in error. run() may return a promise.
 */
export function actionButton(label, cls, run, error, attrs = {}) {
  const button = el("button", { type: "button", class: cls, ...attrs, onclick: () => working(button, run, error) }, label);
  return button;
}

export async function working(button, run, error) {
  if (button.disabled) {
    return;
  }
  const label = [...button.childNodes];
  button.disabled = true;
  button.classList.add("busy");
  button.replaceChildren(t("working"));
  if (error) {
    showError(error, null);
  }
  try {
    await run();
  } catch (err) {
    showError(error ?? button.parentElement, err);
  } finally {
    button.disabled = false;
    button.classList.remove("busy");
    button.replaceChildren(...label);
  }
}

/** SD-06 "Báo lỗi devmap"; loaded when used, most pages never need it. */
export async function reportBug(about) {
  (await import("./self.js")).openReport(about);
}

export function showError(target, err) {
  target.replaceChildren(err ? el("p", { class: "error" }, err.message || String(err), err.internal ? [" ", el("button", { type: "button",
    class: "link", onclick: () => reportBug({ error: err.message, at: err.at }) }, t("self.report"))] : null) : "");
}

/**
 * OS notification (SRS "Hiển thị tiến trình") whenever the PMO is not looking at this page: another tab, another app, or the
 * browser behind other windows. The same tag replaces, so several tabs of one project do not stack.
 * sticky: stays on screen until clicked (the PMO has to decide or answer).
 */
export function notify(title, body, tag, onclick, sticky = false) {
  if (!("Notification" in window) || Notification.permission !== "granted" || document.hasFocus()) {
    return;
  }
  const n = new Notification(title, { body, tag, requireInteraction: sticky, icon: document.querySelector("link[rel=icon]")?.href });
  n.onclick = () => {
    window.focus();
    onclick?.();
    n.close();
  };
}
