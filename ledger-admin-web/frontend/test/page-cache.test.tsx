// SPDX-License-Identifier: AGPL-3.0-or-later
// What a page that was kept, or brought back by the browser, promises: it is on the screen at once, nothing is written from it
// before the server has answered for it, and no answer of one page is shown as another.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { router } from "@inertiajs/react";
import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { expect, onTestFinished, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { askedNow, forgetPages, keepPage, keptPage, MAX_AGE_MS } from "@/lib/page-cache";
import { isOld } from "@/lib/page-state";
import { CHECK_LIMIT_MS, saysTheSame } from "@/lib/page-visits";
import { postOnce } from "@/lib/requests";
import type { AppInfo } from "@/lib/types";
import { forgetLoaded, resolveOrReload } from "@/pages/resolve";
import app from "./app.json";
import { dialog, headAction, held, type Opened, openPage, type PageData, sample, withProps } from "./page";

veridgerKind("UNIT");

const menuLink = (name: string) => within(screen.getByRole("navigation", { name: t("nav.label") })).getByRole("link", { name });
const heading = (name: string) => screen.findByRole("heading", { level: 1, name });
const search = () => screen.getByRole<HTMLInputElement>("textbox", { name: t("ui.findInList") });
/** The button that sends a form which stands on the page of the attachments. */
const save = () => screen.getByRole<HTMLButtonElement>("button", { name: t("attachments.limit.save") });
/** What is locked takes no input: it is inert while the page is checked, and disabled once the check has failed. */
const locked = (element: Element = save()) => element.matches(":disabled") || element.closest("[inert]") !== null;

/** The tasks are on the screen, and the attachments and the tasks were both shown before, so both are kept. */
async function kept(): Promise<Opened & { attachments: PageData; tasks: PageData }> {
  const attachments = await sample("attachments");
  const tasks = await sample("tasks");
  const opened = await openPage(attachments);
  opened.answer(({ url }) => ({ page: url.startsWith("/tasks") ? tasks : attachments }));
  await opened.user.click(menuLink(t("nav.tasks")));
  await heading(t("nav.tasks"));
  await opened.answered();
  await opened.user.click(menuLink(t("nav.attachments")));
  await heading(t("nav.attachments"));
  await opened.answered();
  await waitFor(() => expect(locked()).toBe(false));
  await opened.user.click(menuLink(t("nav.tasks")));
  await heading(t("nav.tasks"));
  await opened.answered();
  await waitFor(() => expect(isOld()).toBe(false));
  opened.sent.length = 0;
  return { ...opened, attachments, tasks };
}

const comeBack = () =>
  act(async () => {
    const event = new Event("pageshow");
    Object.defineProperty(event, "persisted", { value: true });
    window.dispatchEvent(event);
  });

test("a kept page is shown at once with what writes locked, without looking so, until the server has answered", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8895", async () => {
  const { user, sent, answer, attachments } = await kept();
  const check = held();
  answer(() => check.reply);

  await user.click(menuLink(t("nav.attachments")));

  await heading(t("nav.attachments"));
  const button = save();
  expect(locked(button)).toBe(true);
  expect(button.matches(":disabled")).toBe(false);
  expect(menuLink(t("nav.tasks")).closest("[inert]")).toBeNull();
  expect(postOnce("/projects/default", {})).toBe(false);

  await waitFor(() => expect(sent).toHaveLength(1));
  check.release({ page: attachments });
  await waitFor(() => expect(locked()).toBe(false));
  // an answer that says the same draws nothing anew
  expect(button.isConnected).toBe(true);
}));

test("a filter works while its kept page is being checked", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8896", async () => {
  const { user, sent, answer, tasks } = await kept();
  await user.click(menuLink(t("nav.attachments")));
  await heading(t("nav.attachments"));
  await waitFor(() => expect(locked()).toBe(false));
  answer(() => held().reply);
  await user.click(menuLink(t("nav.tasks")));
  await heading(t("nav.tasks"));
  expect(isOld()).toBe(true);
  expect(locked(search())).toBe(false);
  const box = search();
  answer(({ url }) => ({ page: { ...tasks, url } }));
  sent.length = 0;

  await user.type(search(), "release{Enter}");

  await waitFor(() => expect(sent.some((one) => one.url.includes("q=release"))).toBe(true));
  await waitFor(() => expect(isOld()).toBe(false));
  // the page is not drawn anew under the person who works in it
  expect(box.isConnected).toBe(true);
}));

test("a page that says something else in its answer is drawn anew", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8897", async () => {
  const { user, answer, attachments } = await kept();
  const check = held();
  answer(() => check.reply);
  await user.click(menuLink(t("nav.attachments")));
  await heading(t("nav.attachments"));
  const button = save();

  check.release({ page: withProps(attachments, { manifestLimit: 512 }) });

  await waitFor(() => expect(locked()).toBe(false));
  expect(button.isConnected).toBe(false);
}));

test("a kept page whose code is not loaded is not shown before its answer", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8898", async () => {
  const { user, sent, answer } = await kept();
  const page = held();
  answer(() => page.reply);
  forgetLoaded();

  await user.click(menuLink(t("nav.attachments")));
  await waitFor(() => expect(sent).toHaveLength(1));

  expect(screen.getByRole("heading", { level: 1, name: t("nav.tasks") })).toBeTruthy();
}));

test("a link used right after that of a kept page wins, whenever the answers come", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8899", async () => {
  const { answer, answered, attachments } = await kept();
  const specs = await sample("specs");
  const late = held();
  answer(({ url }) => (url.startsWith("/attachments") ? late.reply : { page: specs }));

  fireEvent.click(menuLink(t("nav.attachments")));
  fireEvent.click(menuLink(t("nav.specs")));
  await heading(t("nav.specs"));
  late.release({ page: attachments });
  await answered();

  expect(screen.getByRole("heading", { level: 1, name: t("nav.specs") })).toBeTruthy();
  expect(location.pathname).toBe("/specs");
}));

test("the page of the way back is old: it is asked for again, and nothing is written from it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8900", async () => {
  const { user, sent, answer, attachments, tasks } = await kept();
  answer(() => ({ page: attachments }));
  await user.click(menuLink(t("nav.attachments")));
  await heading(t("nav.attachments"));
  await waitFor(() => expect(locked()).toBe(false));
  answer(() => ({ page: tasks }));
  await user.click(menuLink(t("nav.tasks")));
  await heading(t("nav.tasks"));
  await waitFor(() => expect(isOld()).toBe(false));
  const check = held();
  answer(() => check.reply);
  sent.length = 0;

  act(() => window.history.back());

  await heading(t("nav.attachments"));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.headers["X-Veridger-Check"]).toBe("1");
  expect(locked()).toBe(true);
  expect(postOnce("/projects/default", {})).toBe(false);

  check.release({ page: attachments });
  await waitFor(() => expect(locked()).toBe(false));
}));

test("a page that the browser brings back whole is checked; one that cannot be checked says so, and can still sign out", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8901", async () => {
  const attachments = await sample("attachments");
  const { user, sent, answer } = await openPage(attachments);
  answer(() => Promise.reject(new Error("connection lost")));

  await comeBack();

  expect(await screen.findByText(t("navigation.failed"))).toBeTruthy();
  expect(save().matches(":disabled")).toBe(true);
  answer(() => ({ page: attachments }));
  await user.click(screen.getByRole("button", { name: t("navigation.retry") }));
  await waitFor(() => expect(locked()).toBe(false));
  expect(screen.queryByText(t("navigation.failed"))).toBeNull();

  answer(() => Promise.reject(new Error("connection lost")));
  await comeBack();
  await screen.findByText(t("navigation.failed"));
  sent.length = 0;
  await user.click(screen.getByRole("button", { name: t("nav.logout") }));
  await waitFor(() => expect(sent.map((one) => [one.method, one.url])).toEqual([["POST", "/logout"]]));
}));

async function openedIssues() {
  const issues = await sample("issues");
  return { ...(await openPage(issues)), issues };
}

test("a check that never ends is given up after its time limit", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8902", async () => {
  const { answer } = await openedIssues();
  answer(() => held().reply);
  vi.useFakeTimers();

  await comeBack();
  expect(screen.queryByText(t("navigation.failed"))).toBeNull();
  await act(() => vi.advanceTimersByTimeAsync(CHECK_LIMIT_MS));

  expect(screen.getByText(t("navigation.failed"))).toBeTruthy();
}));

test("what an open dialog holds is locked while its page is old, and the dialog can still be closed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8903", async () => {
  const page = await sample("sessions");
  const { user, answer } = await openPage(page);
  await headAction(user, t("sessions.policy.change"));
  const box = await dialog(t("sessions.policy.title"));
  const send = () => within(box).getByRole<HTMLButtonElement>("button", { name: t("sessions.policy.save") });
  const close = () => within(box).getByRole<HTMLButtonElement>("button", { name: t("common.close") });
  answer(() => held().reply);

  await comeBack();

  expect(locked(send())).toBe(true);
  expect(send().matches(":disabled")).toBe(false);
  expect(locked(close())).toBe(false);

  answer(() => Promise.reject(new Error("connection lost")));
  await comeBack();
  await waitFor(() => expect(send().matches(":disabled")).toBe(true));
  expect(locked(close())).toBe(false);
}));

/** What the server says about the policy of the sessions after another write or another reading. */
const newer = (page: PageData, more: Record<string, unknown> = {}) =>
  withProps(page, { policyForm: { ...(page.props.policyForm as object), shown: "newer" }, ...more });

test.each<[string, Record<string, unknown>, boolean]>([
  ["a write that succeeded", {}, true],
  ["a write that was refused", { formErrorDetail: "not possible" }, false],
])("a form reads the version that it was filled from anew only after %s changed the page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8904", async (_, more, anew) => {
  const page = await sample("sessions");
  const { user, sent, answer, answered } = await openPage(page);
  await headAction(user, t("sessions.policy.change"));
  const box = await dialog(t("sessions.policy.title"));

  answer(() => ({ page: newer(page, more) }));
  act(() => void postOnce("/projects/default", {}));
  await waitFor(() => expect(sent).toHaveLength(1));
  await answered();
  await user.click(within(box).getByRole("button", { name: t("sessions.policy.save") }));

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.form.shown).toBe(anew ? "newer" : (page.props.policyForm as { shown: string }).shown);
}));

test("a form keeps the version that it was filled from when a reading brings a newer one", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8905", async () => {
  const page = await sample("sessions");
  const { user, sent, answer, answered } = await openPage(page);
  await headAction(user, t("sessions.policy.change"));
  const box = await dialog(t("sessions.policy.title"));

  answer(() => ({ page: newer(page) }));
  act(() => router.reload());
  await waitFor(() => expect(sent).toHaveLength(1));
  await answered();
  await user.click(within(box).getByRole("button", { name: t("sessions.policy.save") }));

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.form.shown).toBe((page.props.policyForm as { shown: string }).shown);
}));

test("when the session has ended, the old page and its menu leave the screen", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8906", async () => {
  const signIn = await sample("login");
  const { answer } = await openedIssues();
  answer(() => ({ page: signIn }));

  await comeBack();

  expect(await screen.findByText(t("navigation.expired"))).toBeTruthy();
  expect(screen.queryByRole("navigation", { name: t("nav.label") })).toBeNull();
  expect(screen.queryByRole("textbox", { name: t("ui.findInList") })).toBeNull();
}));

test("only what the server makes anew for every answer is left out when two answers are compared", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8907", () => {
  expect(saysTheSame({ operationKey: "a", now: "1", rows: [1] }, { operationKey: "b", now: "2", rows: [1] })).toBe(true);
  expect(saysTheSame({ a: 1, b: 2 }, { b: 2, a: 1 })).toBe(true);
  expect(saysTheSame({ signingKeys: ["a"] }, { signingKeys: ["b"] })).toBe(false);
  expect(saysTheSame({ rows: [1] }, { rows: [2] })).toBe(false);
}));

const told = app as unknown as AppInfo;
const answerOf = (url: string, component: string, info: Partial<AppInfo> = {}) => ({ component, url, props: { app: { ...told, ...info } } });

test("an answer is kept only when the server allows it, and an error takes the kept page of its address away", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8908", () => {
  forgetPages();
  const keep = (component: string, info?: Partial<AppInfo>) => keepPage(answerOf("/kept-by-answer", component, info), askedNow());

  keep("tasks");
  expect(keptPage("/kept-by-answer")?.component).toBe("tasks");
  expect(keptPage("/kept-by-answer")?.props).not.toHaveProperty("app");
  keep("error");
  expect(keptPage("/kept-by-answer")).toBeUndefined();
  keep("tasks");
  keep("tasks", { keep: false });
  expect(keptPage("/kept-by-answer")).toBeUndefined();
  keep("tasks", { keep: undefined });
  expect(keptPage("/kept-by-answer")).toBeUndefined();
}));

test("an answer that was asked for before the pages were forgotten is not kept", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8909", () => {
  const asked = askedNow();
  forgetPages();

  keepPage(answerOf("/asked-before", "tasks"), asked);

  expect(keptPage("/asked-before")).toBeUndefined();
}));

test("a kept page older than a sign-in session can live is not shown", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8910", () => {
  vi.useFakeTimers();
  forgetPages();
  keepPage(answerOf("/old", "tasks"), askedNow());

  vi.advanceTimersByTime(MAX_AGE_MS);

  expect(keptPage("/old")).toBeUndefined();
}));

test("a page whose code is gone loads the document anew, once for an address", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8911", async () => {
  forgetLoaded();
  const pages = { "./shared/gone.tsx": () => Promise.reject(new Error("the file is not there")) };
  const go = vi.fn();
  vi.spyOn(console, "error").mockImplementation(() => {});

  void resolveOrReload("gone", "desktop", "/gone", { pages, go });
  await vi.waitFor(() => expect(go).toHaveBeenCalledWith("/gone"));

  // the document that was loaded anew
  forgetLoaded();
  await expect(resolveOrReload("gone", "desktop", "/gone", { pages, go })).rejects.toThrow("the file is not there");
  expect(go).toHaveBeenCalledTimes(1);
}));

test("where the browser blocks its storage, a document loads itself anew at most once, and never for its first page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8912", async () => {
  forgetLoaded();
  const blocked = () => {
    throw new Error("the storage is blocked");
  };
  vi.spyOn(Storage.prototype, "getItem").mockImplementation(blocked);
  vi.spyOn(Storage.prototype, "setItem").mockImplementation(blocked);
  vi.spyOn(console, "error").mockImplementation(() => {});
  const pages = { "./shared/here.tsx": async () => ({ default: () => null }), "./shared/gone.tsx": () => Promise.reject(new Error("the file is not there")) };
  const go = vi.fn();
  const gone = () => resolveOrReload("gone", "desktop", "/gone", { pages, go });

  await expect(gone()).rejects.toThrow("the file is not there");
  expect(go).not.toHaveBeenCalled();

  await resolveOrReload("here", "desktop", "/here", { pages, go });
  void gone();
  await vi.waitFor(() => expect(go).toHaveBeenCalledTimes(1));
  await expect(gone()).rejects.toThrow("the file is not there");
  expect(go).toHaveBeenCalledTimes(1);
  vi.restoreAllMocks();
}));

/** Keeps a page that nothing else asks for, and tells whether it is still there. */
const keepOne = () => keepPage(answerOf("/kept-beside", "tasks"), askedNow());
const stillKept = () => keptPage("/kept-beside") !== undefined;

test("a write empties the kept pages at its start and at its end, also when it failed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8913", async () => {
  const { sent, answer } = await openedIssues();
  let fail = (_: Error) => {};
  answer(() => new Promise((_, reject) => (fail = reject)));
  keepOne();

  act(() => void postOnce("/projects/default", {}));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(stillKept()).toBe(false);

  // what is asked for while the write is on its way is not right after it either
  keepOne();
  expect(stillKept()).toBe(true);
  await act(async () => fail(new Error("connection lost")));

  await waitFor(() => expect(stillKept()).toBe(false));
}));

test("a message of another tab empties the kept pages", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8914", async () => {
  const listeners: (() => void)[] = [];
  const before = globalThis.BroadcastChannel;
  onTestFinished(() => void (globalThis.BroadcastChannel = before));
  vi.stubGlobal(
    "BroadcastChannel",
    class {
      addEventListener(_: string, listener: () => void) {
        listeners.push(listener);
      }
      postMessage() {}
      close() {}
    },
  );
  await openedIssues();
  keepOne();
  expect(stillKept()).toBe(true);

  listeners.at(-1)!();

  expect(stillKept()).toBe(false);
}));

test("the token of a page that the history brought back is not sent", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8915", async () => {
  const issues = await sample("issues");
  const tasks = await sample("tasks");
  const { user, sent, answer, answered } = await openPage(issues, { app: { csrf: "first" } });
  const body = {
    errors: {},
    version: "test",
    clearHistory: false,
    encryptHistory: false,
    ...tasks,
    props: { errors: {}, ...tasks.props, app: { ...told, csrf: "second", device: "desktop" } },
  };
  answer(() => ({ body: JSON.stringify(body), headers: { "x-inertia": "true", "content-type": "application/json" } }));
  await user.click(menuLink(t("nav.tasks")));
  await heading(t("nav.tasks"));
  await answered();
  answer(() => held().reply);
  sent.length = 0;

  act(() => window.history.back());
  await heading(t("nav.issues"));
  await waitFor(() => expect(sent).toHaveLength(1));
  act(() => void postOnce("/logout"));

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.headers["X-CSRF-TOKEN"]).toBe("second");
}));
