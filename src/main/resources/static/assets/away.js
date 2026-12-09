// Away mode over Telegram (FR-193, FR-199 → FR-204): top-bar switch, pairing pop-up with the code, fixed banners.
import { t } from "./i18n.js";
import { api, el, fill } from "./lib.js";

let view = null;
let dialog = null;
let timer = null;
let slotEl = null;
let bannerEl = null;

/** True when the ticket's result approval was postponed from Telegram ("Duyệt khi tôi quay lại"). */
export function remindedLater(project, id) {
  return Boolean(view?.remindLater?.includes(`${project}/${id}`));
}

/** events: the page's own EventSource ("away" events reach every tab); a second stream per tab would eat the browser's 6 connections. */
export async function mountAway(slot, banner, events) {
  slotEl = slot;
  bannerEl = banner;
  await refresh();
  events.addEventListener("away", refresh);
  document.addEventListener("keydown", (e) => {
    if (view?.configured && view.hotkey && matches(e, view.hotkey) && view.mode === "OFF") {
      e.preventDefault();
      start();
    }
  });
  const params = new URLSearchParams(location.search);
  if (params.get("away") === "1") { // from the tray menu
    params.delete("away");
    history.replaceState(null, "", location.pathname + (params.size ? `?${params}` : "") + location.hash);
    if (view?.configured && view.mode === "OFF") {
      start();
    }
  }
}

function matches(e, combo) {
  const parts = combo.toLowerCase().split("+").map((p) => p.trim());
  const key = parts.pop();
  return e.key.toLowerCase() === key && e.altKey === parts.includes("alt") && e.shiftKey === parts.includes("shift")
    && e.ctrlKey === parts.includes("ctrl");
}

async function refresh() {
  try {
    view = await api("/api/away");
  } catch {
    return;
  }
  render();
}

function render() {
  if (!view.configured) {
    fill(slotEl);
    fill(bannerEl);
    return;
  }
  if (view.mode === "ON") {
    fill(slotEl, el("span", { class: "away-pill on", title: t("away.onHint") }, t("away.on")),
      el("button", { type: "button", class: "link small", onclick: () => api("/api/away/off", { method: "POST" }).then(refresh) },
        t("away.off")));
  } else {
    fill(slotEl, el("button", { type: "button", class: "small", title: `${t("away.startHint")} (${view.hotkey})`,
      disabled: !view.holder, onclick: start }, t("away.start")));
  }
  fill(bannerEl,
    view.mode === "ON" && view.remoteSince ? el("div", { class: "away-banner", role: "status" },
      t("away.remote", { time: view.remoteSince })) : null,
    view.lockedUntil ? el("div", { class: "away-banner warn", role: "alert" }, t("away.locked", { time: view.lockedUntil })) : null);
  renderDialog();
}

async function start() {
  try {
    view = await api("/api/away/start", { method: "POST" });
    render();
  } catch (err) {
    alert(err.message);
  }
}

/** FR-199: the code, a countdown and Huỷ; closes on "Đã kết nối Telegram" or shows why it failed (FR-202). */
function renderDialog() {
  if (view.mode !== "PAIRING" && !dialog) {
    return;
  }
  if (!dialog) {
    dialog = el("dialog", { class: "away-dialog" });
    document.body.append(dialog);
    dialog.addEventListener("cancel", (e) => e.preventDefault());
  }
  clearInterval(timer);
  if (view.mode === "PAIRING") {
    const left = el("div", { class: "muted" });
    const tickDown = () => {
      const s = Math.max(0, Math.round((Date.parse(view.expiresAt) - Date.now()) / 1000));
      left.textContent = t("away.left", { time: `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}` });
    };
    tickDown();
    timer = setInterval(tickDown, 1000);
    fill(dialog, el("h3", {}, t("away.pairTitle")), el("p", {}, t("away.pairHint")),
      el("div", { class: "away-code", "aria-label": t("away.code") }, view.code), left,
      el("div", { class: "row" }, el("button", { type: "button", onclick: () => api("/api/away/cancel", { method: "POST" }).then(refresh) },
        t("away.cancel"))));
  } else if (view.mode === "ON") {
    fill(dialog, el("p", { class: "ok" }, t("away.connected")));
    setTimeout(closeDialog, 2000);
  } else {
    if (!view.failure) {
      closeDialog();
      return;
    }
    fill(dialog, el("p", { class: "warn" }, t("away.failed", { why: view.failure })),
      el("div", { class: "row" }, el("button", { type: "button", onclick: closeDialog }, t("away.close"))));
  }
  if (dialog && !dialog.open) {
    dialog.showModal();
  }
}

function closeDialog() {
  clearInterval(timer);
  dialog?.close();
  dialog?.remove();
  dialog = null;
}
