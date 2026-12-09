// Trang chủ → Telegram (FR-187 → FR-192): machine settings of away mode. Token and PIN go in, never come back.
import { t } from "./i18n.js";
import { api, el, fill, showError } from "./lib.js";

const GROUPS = ["QUESTION", "GATE", "BLOCKED", "STALL", "STATUS"];
const LEVELS = ["NOW", "DIGEST", "OFF"];

export async function renderTelegramSettings(box) {
  let v;
  try {
    v = await api("/api/telegram");
  } catch (err) {
    showError(box, err);
    return;
  }
  const status = el("div", { role: "status" });
  const again = () => renderTelegramSettings(box);
  const call = async (path, method, body, done) => {
    try {
      const r = await api(path, { method, body });
      if (done) {
        done(r);
      } else {
        again();
      }
    } catch (err) {
      showError(status, err);
    }
  };
  const s = v.settings;

  // FR-188 token
  const tokenInput = el("input", { type: "password", autocomplete: "off", placeholder: "123456:ABC…" });
  const token = v.tokenSaved
    ? el("div", { class: "row" }, el("span", {}, t("tg.tokenSaved")),
      el("button", { type: "button", class: "link", onclick: () => fill(token, tokenInput, saveToken) }, t("tg.replace")),
      el("button", { type: "button", class: "link danger", onclick: () => call("/api/telegram/token", "DELETE") }, t("tg.remove")))
    : el("div", { class: "row" }, tokenInput);
  const saveToken = el("button", { type: "button", onclick: () => call("/api/telegram/token", "POST", { token: tokenInput.value }) },
    t("tg.save"));
  if (!v.tokenSaved) {
    token.append(saveToken);
  }

  // FR-188 chat ID
  const chatInput = el("input", { value: s.chatId ?? "", inputmode: "numeric", class: "short" });
  const found = el("span", { class: "muted" }, s.chatName ? `(${s.chatName})` : "");
  const discover = el("button", { type: "button", disabled: !v.tokenSaved, onclick: async () => {
    try {
      await api("/api/telegram/discover", { method: "POST" });
      discover.disabled = true;
      found.textContent = t("tg.discovering");
      const poll = setInterval(async () => {
        const d = await api("/api/telegram/discover");
        if (d.chatId) {
          clearInterval(poll);
          if (confirm(t("tg.discovered", { id: d.chatId, name: d.name }))) {
            call("/api/telegram/chat", "PUT", { chatId: d.chatId, chatName: d.name });
          } else {
            again();
          }
        } else if (!d.waiting) {
          clearInterval(poll);
          found.textContent = t("tg.discoverTimeout");
          discover.disabled = false;
        }
      }, 2000);
    } catch (err) {
      showError(status, err);
    }
  } }, t("tg.discover"));

  // FR-191 PIN
  const pin1 = el("input", { type: "password", inputmode: "numeric", autocomplete: "off", class: "short", placeholder: "PIN" });
  const pin2 = el("input", { type: "password", inputmode: "numeric", autocomplete: "off", class: "short", placeholder: t("tg.pinAgain") });
  const remote = el("input", { type: "checkbox", checked: s.pinEnabled, disabled: !v.pinSet });
  remote.addEventListener("change", () => call("/api/telegram/pin", "POST", { enabled: remote.checked }));

  // FR-192 options
  const opts = { ...s };
  const levels = { ...s.levels };
  const num = (key, min) => {
    const input = el("input", { type: "number", min, value: s[key], class: "short" });
    input.addEventListener("change", () => { opts[key] = Number(input.value); });
    return input;
  };
  const check = (key) => {
    const box2 = el("input", { type: "checkbox", checked: s[key] });
    box2.addEventListener("change", () => { opts[key] = box2.checked; });
    return box2;
  };
  const text = (key, attrs = {}) => {
    const input = el("input", { value: s[key] ?? "", ...attrs });
    input.addEventListener("change", () => { opts[key] = input.value; });
    return input;
  };
  const levelRows = GROUPS.map((g) => {
    const sel = el("select", {}, LEVELS.map((l) => el("option", { value: l, selected: levels[g] === l }, t(`tg.level.${l}`))));
    sel.addEventListener("change", () => { levels[g] = sel.value; });
    return el("label", { class: "inline" }, t(`tg.group.${g}`), " ", sel);
  });

  fill(box,
    el("p", { class: "muted small" }, t("tg.intro")),
    el("label", {}, el("span", {}, t("tg.token")), token),
    el("label", {}, el("span", {}, t("tg.chat")), el("span", { class: "row" }, chatInput,
      el("button", { type: "button", onclick: () => call("/api/telegram/chat", "PUT", { chatId: Number(chatInput.value) || null }) },
        t("tg.save")), discover, found)),
    el("div", { class: "row" }, el("button", { type: "button", disabled: !v.tokenSaved || !s.chatId,
      onclick: () => call("/api/telegram/test", "POST", undefined, (r) => fill(status, el("p", { class: "ok" }, r.ok))) },
    t("tg.test"))),
    el("label", {}, el("span", {}, t("tg.machine")), text("machineName", { placeholder: v.machine })),
    el("fieldset", {}, el("legend", {}, t("tg.pin")),
      el("label", { class: "inline" }, remote, " ", t("tg.remote")),
      el("div", { class: "row" }, pin1, pin2, el("button", { type: "button",
        onclick: () => call("/api/telegram/pin", "POST", { pin: pin1.value, again: pin2.value, enabled: true }) },
      v.pinSet ? t("tg.changePin") : t("tg.setPin"))),
      el("small", { class: "muted" }, t("tg.pinHint"))),
    el("fieldset", {}, el("legend", {}, t("tg.options")),
      el("div", {}, levelRows),
      el("label", { class: "inline" }, t("tg.digest"), " ", num("digestMinutes", 5)),
      el("label", { class: "inline" }, t("tg.stall"), " ", num("stallMinutes", 5)),
      el("label", { class: "inline" }, t("tg.codeMinutes"), " ", num("codeMinutes", 1)),
      el("div", { class: "row" }, el("label", { class: "inline" }, check("quietEnabled"), " ", t("tg.quiet")),
        text("quietFrom", { type: "time", class: "short" }), text("quietTo", { type: "time", class: "short" })),
      el("label", { class: "inline" }, check("keepAwake"), " ", t("tg.keepAwake")),
      el("small", { class: "muted" }, t("tg.keepAwakeHint")),
      el("label", { class: "inline" }, check("confirmAutoOff"), " ", t("tg.confirmAutoOff")),
      el("label", { class: "inline" }, check("allowPush"), " ", t("tg.allowPush")),
      el("label", { class: "inline" }, t("tg.hotkey"), " ", text("awayHotkey", { class: "short" })),
      el("div", { class: "row" }, el("button", { type: "button", class: "primary",
        onclick: () => call("/api/telegram", "PUT", { ...opts, levels }) }, t("tg.saveOptions")))),
    el("p", { class: "warn small" }, t("tg.e2e")),
    v.security.length ? el("details", {}, el("summary", {}, t("tg.security")),
      el("pre", { class: "small" }, v.security.join("\n"))) : null,
    status);
}
