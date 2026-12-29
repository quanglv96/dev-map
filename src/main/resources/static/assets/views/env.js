// BR-31 / BR-34: what this machine misses for the test runs of a ticket. Each line says what, which version, why, from where and where
// to; the PMO installs all of it with one click, does it by hand, or goes on without a gate.
import { t } from "../i18n.js";
import { el } from "../lib.js";

const label = (need) => `${need.name}${need.version ? ` ${need.version}` : ""}`;
const asksVersion = (need) => !need.version && ["jdk", "node", "maven", "python"].includes(need.kind);
const asksValue = (need) => need.kind === "var";
export const installable = (need) => need.kind !== "other";

/** What the PMO typed on the card, as the server takes it: { keys, versions, values }. keys = every need the card showed. */
export function approval(needs, typed) {
  const filled = (test) => needs.filter((n) => test(n) && typed(n.key)?.trim());
  return { keys: needs.map((n) => n.key),
    versions: Object.fromEntries(filled(asksVersion).map((n) => [`${n.items[0]}:${n.kind}`, typed(n.key).trim()])),
    values: Object.fromEntries(filled(asksValue).map((n) => [n.key, typed(n.key).trim()])) };
}

/** { lines, main, more } for the card of views/todo.js. */
export function envChoices(card, ctx) {
  const inputs = new Map();
  const field = (need) => {
    if (!asksVersion(need) && !asksValue(need)) {
      return null;
    }
    const input = el("input", { type: asksValue(need) ? "password" : "text", autocomplete: "off", spellcheck: false, "aria-label": label(need),
      placeholder: t(asksValue(need) ? "env.value" : "env.version"), oninput: () => input.classList.toggle("unsaved", input.value !== "") });
    inputs.set(need.key, input);
    return input;
  };
  const rows = card.needs.map((need) => el("li", {}, el("strong", {}, label(need)), " ", field(need),
    el("small", { class: "muted block" }, [need.basis && t("env.basis", { x: need.basis }), need.source && t("env.source", { x: need.source }),
      need.place && t("env.place", { x: need.place })].filter(Boolean).join(" · ")),
    installable(need) ? null : el("small", { class: "block" }, need.guide)));
  const guide = el("ul", { class: "small", hidden: true }, card.needs.map((need) => el("li", {}, need.guide)));
  const recheck = { label: t("env.recheck"), run: () => ctx.post("/env/recheck"), cls: "secondary" };
  const install = { label: t(card.needs.every(asksValue) ? "env.save" : "env.install"), run: () => {
    const missing = [...inputs.values()].find((i) => !i.value.trim());
    if (missing) {
      missing.focus();
      throw new Error(t("env.fill"));
    }
    inputs.forEach((i) => i.classList.remove("unsaved"));
    return ctx.post("/env/install", approval(card.needs, (key) => inputs.get(key)?.value));
  } };
  const some = card.needs.some(installable);
  return { lines: [card.error ? el("p", { class: "error small" }, card.error) : null, el("ul", { class: "env-needs" }, rows),
    card.needs.some(asksValue) ? el("p", { class: "small muted" }, t("env.testOnly")) : null, guide],
  main: some ? install : recheck,
  more: [some ? { label: t("env.byHand"), run: () => { guide.hidden = false; }, cls: "secondary" } : null, some ? { ...recheck, cls: "link" } : null,
    { label: t("env.skip"), run: () => ctx.post("/env/skip"), cls: "secondary" }].filter(Boolean) };
}
