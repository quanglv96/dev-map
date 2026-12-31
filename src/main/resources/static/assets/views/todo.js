// BR-16 / BR-18: the one card "Việc cần bạn" of a ticket. What to do comes from the ticket's summary (view.pmoItems, server side), most
// important first: plain words, one main button that settles it, the rest one click away as "còn n việc".
import { t } from "../i18n.js";
import { actionButton, el, fill } from "../lib.js";
import { allows, gateQuestion, itemAction, todo } from "../flow.js";
import { envChoices } from "./env.js";

const RED = ["env", "agent_error", "base_conflict", "sync_conflict", "overlap", "needs_pmo", "dependency", "stalled"];
const GATE = ["env", "agent_error", "needs_pmo", "stalled", "question"];

/**
 * What a kind of item needs: { lines, main, more } with buttons as { label, run, cls }. ctx: the ticket as the page has it
 * ({ task, view, waivable }) and what can be done with it (post, openTab, openBrief, reject, verbose, waive, push, runGate, jira).
 */
export function choices(item, ctx) {
  const { task, view, post } = ctx;
  const button = (label, run, cls = "secondary") => ({ label, run, cls });
  const clear = (flag) => () => post("/flags/clear", { flag });
  switch (item.kind) {
    case "approve":
      return { lines: [ctx.approveNote], main: button(t("act.ready"), ctx.approve),
        more: [button(t("card.details"), ctx.openBrief), button(t("act.analysis.wait_approval"), ctx.reject)] };
    case "confirm":
      if (ctx.assist) {
        return { lines: ctx.confirmLines, main: button(t("act.accept"), ctx.accept),
          more: [button(t("output.read"), () => ctx.openTab("output")), button(t("act.implement.wait_confirm"), ctx.reject)] };
      }
      return { lines: ctx.confirmLines, main: button(Object.values(task.pushState ?? {}).includes("FAILED") ? t("push.retry") : t("act.push"), ctx.push),
        more: [button(t("card.details"), ctx.openBrief), button(t("act.implement.wait_confirm"), ctx.reject), button(t("verbose.title"), ctx.verbose, "link")] };
    case "scope":
      return { lines: [item.detail, t("scopeApproveHint")], main: button(t("approve"), () => post("/dev/approve-all")),
        more: [button(t("card.viewDiff"), () => ctx.openTab("code"), "link")] };
    case "question": {
      const n = view.pmoItems.filter((i) => i.kind === "question").length;
      return { title: t("head.questions", { n }), lines: [item.title], main: button(t("answerNow"), () => ctx.openTab("questions")), more: [] };
    }
    case "env":
      if (ctx.env?.needs.length) {
        return envChoices(ctx.env, ctx);
      }
      return { lines: [item.detail], main: button(t("unblock.env_unavailable"), clear("env_unavailable")),
        more: [button(t("unblock.skip"), () => ctx.skipStep(item.subject))] };
    case "agent_error":
      return { lines: [item.detail], main: button(t("unblock.agent_error"), clear("agent_error")), more: [] };
    case "base_conflict":
      return { lines: [item.detail], main: button(t("unblock.base_conflict"), clear("base_conflict")), more: [] };
    case "sync_conflict":
      return { lines: [item.detail], main: button(t("todo.seeConflict"), ctx.showConflicts), more: [] };
    case "overlap": {
      const first = (id) => () => post("/room/priority", { first: id });
      return { lines: [item.detail], main: button(t("room.priority", { id: task.id }), first(task.id)),
        more: item.subject.split(",").map((id) => button(t("room.priority", { id }), first(id))) };
    }
    case "proposal": {
      const say = (status) => () => post(`/room/proposals/${encodeURIComponent(item.subject)}`, { status, note: "" });
      return { lines: [item.detail], main: button(t("room.apply"), say("APPLIED")), more: [button(t("room.reject"), say("REJECTED")),
        button(t("todo.seeRoom"), () => ctx.openTab("chat"), "link")] };
    }
    case "needs_pmo":
      return { lines: [item.detail], main: button(t("unblock.needs_pmo"), clear("needs_pmo")),
        more: [button(t("todo.reply"), () => ctx.openTab("chat"), "link")] };
    case "dependency":
      return { lines: [item.detail], main: button(t("unblock.depends_on"), clear("depends_on")), more: [] };
    case "sync_paused":
      return { lines: [item.detail], main: button(t("menu.syncResume"), () => post("/room/pause", { paused: false })), more: [] };
    case "stalled":
      return { lines: [item.detail], main: button(t("todo.goOn"), () => post("/continue")), more: [] };
    case "start_dev":
      return { lines: [item.detail], main: button(t("act.implementNow"), () => post("/implement")), more: [] };
    case "start":
      return { lines: [t("todo.startHint")], main: button(t("act.analyze"), () => post("/analyze")), more: [] };
    case "jira":
      return { lines: [], main: button(t("todo.openJira"), ctx.jira), more: [] };
    default: // a newer server: it is shown, never hidden
      return { lines: [item.detail], main: button(t("todo.seeRoom"), () => ctx.openTab("chat")), more: [] };
  }
}

/** The item on the card: the one the PMO picked from "còn n việc" while it is there, else the most important one. */
export const chosen = (view, picked) => {
  const items = todo(view);
  return items.find((i) => i.key === picked) ?? items[0];
};

/** Fills box with the card; pick(key) shows another item first. Returns { main, reject } buttons for the A / R shortcuts. */
export function todoCard(box, view, ctx, picked, pick, error) {
  const item = chosen(view, picked);
  if (!item || view.readOnly) {
    box.replaceChildren();
    return null;
  }
  const c = choices(item, ctx);
  if (ctx.waivable && !(item.kind === "env" && ctx.env?.needs.length) && GATE.includes(item.kind) && (item.kind !== "question" || gateQuestion(item.title))) { // D-106
    c.more = [...c.more, { label: t("waiveGate"), run: () => ctx.waive(item.kind === "question" ? item.title : ""), cls: "secondary" },
      { label: t("runGate"), run: ctx.runGate, cls: "secondary" }, { label: t("gateCard.log"), run: ctx.gateLog, cls: "link" }];
  }
  const action = itemAction(item.kind, ctx.assist);
  const can = !action || allows(view, action);
  const main = can ? actionButton(c.main.label, "primary", c.main.run, error) : null;
  const more = !can ? [] : c.more.map((b) => actionButton(b.label, b.cls, b.run, error));
  const rest = todo(view).filter((i) => i !== item);
  fill(box, el("section", { class: `card decision ${RED.includes(item.kind) ? "block" : "wait"}`, "aria-label": t("todo.title") },
    el("small", { class: "muted" }, t("todo.title")),
    el("h3", {}, c.title ?? item.title),
    c.lines.flat().filter(Boolean).map((l) => (typeof l === "string" ? el("p", { class: "small clamp3", title: l }, l) : l)),
    el("div", { class: "row wrap decide" }, main, more),
    rest.length ? el("details", { class: "todo-rest" }, el("summary", { class: "small" }, t("todo.rest", { n: rest.length })),
      el("ul", { class: "small" }, rest.map((i) => el("li", {}, i.kind === "question" ? choices(i, ctx).title : i.title, " ",
        el("button", { type: "button", class: "link small", onclick: () => pick(i.key) }, t("todo.pick")))))) : null));
  return !can ? null : { main, reject: ["approve", "confirm"].includes(item.kind) ? more[1] : null };
}
