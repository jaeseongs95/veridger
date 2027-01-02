// SPDX-License-Identifier: AGPL-3.0-or-later
// Opens a page of the console as the browser does: from the data that the server put into the document, against a stand-in server.
import { HttpCancelledError, type HttpClient } from "@inertiajs/core";
import { http, router } from "@inertiajs/react";
import { act, createEvent, fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { vi } from "vitest";
import { t } from "@/lib/i18n";
import type { AppInfo, Device } from "@/lib/types";
import { start } from "@/start";
import app from "./app.json";

type Props = Record<string, unknown>;
export interface PageData {
  component: string;
  url: string;
  props: Props;
}

/** What the page sent: a form is told by its fields, a repeated field as a list. */
export interface Sent {
  method: string;
  url: string;
  headers: Record<string, string>;
  form: Record<string, string | string[]>;
}
type Answer = { status?: number; page?: PageData; body?: string; headers?: Record<string, string> };

const PAGES = import.meta.glob<PageData>("./pages/*.json", { import: "default" });
const VERSION = "test";
let stop: (() => void) | null = null;
/** The visits of the page that have started and not finished yet. */
let visits = 0;
let unwatch: (() => void)[] = [];
/** A page of this file was drawn, so the router, which starts once for a document, has started. */
let drawn = false;

/**
 * Gives the router the next page of the file. A browser starts its router anew with each document; here it would stay on the page of
 * the last test, and what the next one changes on its own page, such as a secret that is shown once, would bring that page back.
 */
const handOver = ({ component, url, props }: PageData) =>
  act(() => new Promise<void>((done) => router.replace({ component, url, props, onFinish: () => done() })));

/** The data of a page as the server of the example projects gave it (`test/pages`); each call gives a copy of its own. */
export async function sample(name: string): Promise<PageData> {
  const load = PAGES[`./pages/${name}.json`];
  if (!load) throw new Error(`there is no sample of the page ${name}`);
  return structuredClone(await load());
}

const full = (page: PageData, info: Partial<AppInfo>) => ({
  errors: {},
  version: VERSION,
  clearHistory: false,
  encryptHistory: false,
  ...page,
  props: { errors: {}, ...page.props, app: { ...app, ...info } },
});

function fieldsOf(data: unknown): Sent["form"] {
  const form: Sent["form"] = {};
  const entries =
    data instanceof FormData
      ? [...data.entries()].map(([name, value]): [string, string] => [name, String(value)])
      : [...new URLSearchParams(typeof data === "string" ? data : "")];
  for (const [name, value] of entries) {
    const before = form[name];
    form[name] = before === undefined ? value : [...(Array.isArray(before) ? before : [before]), value];
  }
  return form;
}

export interface Opened {
  /** Every request that the page sent, in its order. */
  sent: Sent[];
  /** Says how the server answers from now on; without it a request gets the page that is open. */
  answer: (how: (request: Sent) => Answer | Promise<Answer>) => void;
  user: ReturnType<typeof userEvent.setup>;
  /** The server has given every answer that it was asked for, and the page has taken them. */
  answered: () => Promise<void>;
}

/**
 * Opens a page, given as the name of a sample or as its data. `props` replaces properties of the page, `app` what every page is
 * told; the language is English unless `app.locale` says otherwise. `storage` is what the browser has kept from before.
 */
export async function openPage(
  what: string | PageData,
  options: { device?: Device; props?: Props; app?: Partial<AppInfo>; storage?: Record<string, string> } = {},
): Promise<Opened> {
  closePage();
  for (const [key, value] of Object.entries(options.storage ?? {})) localStorage.setItem(key, value);
  const page = typeof what === "string" ? await sample(what) : what;
  const info = { ...options.app, device: options.device ?? "desktop" };
  const shown = full({ ...page, props: { ...page.props, ...options.props } }, info);
  const sent: Sent[] = [];
  let how: (request: Sent) => Answer | Promise<Answer> = () => ({ page: shown });
  const answers: Promise<unknown>[] = [];
  http.setClient({
    request(config) {
      const response = reply(config);
      answers.push(response);
      return response;
    },
  });
  async function reply(config: Parameters<HttpClient["request"]>[0]) {
    const ready = await http.processRequest(config);
    // a request handler called it off: a browser sends nothing then
    if (ready.signal !== config.signal && ready.signal?.aborted) throw new HttpCancelledError("the request was called off", ready.url);
    const headers = Object.fromEntries(Object.entries(ready.headers ?? {}).map(([name, value]) => [name, String(value)]));
    const request = {
      method: ready.method.toUpperCase(),
      url: ready.url.replace(location.origin, ""),
      headers,
      form: fieldsOf(ready.data),
    };
    sent.push(request);
    const answer = await how(request);
    const body = answer.page ? JSON.stringify(full(answer.page, info)) : (answer.body ?? "");
    return http.processResponse({
      status: answer.status ?? 200,
      data: body,
      headers: { ...(answer.page && { "x-inertia": "true", "content-type": "application/json" }), ...answer.headers },
    });
  }
  window.history.replaceState(null, "", shown.url);
  const data = document.createElement("script");
  data.type = "application/json";
  data.dataset.page = "app";
  data.textContent = JSON.stringify(shown);
  const root = document.createElement("div");
  root.id = "app";
  document.body.replaceChildren(data, root);
  if (drawn) await handOver(shown);
  unwatch = [router.on("start", () => void visits++), router.on("finish", () => void visits--)];
  await act(async () => {
    stop = await start();
  });
  await waitFor(() => {
    if (root.childElementCount === 0) throw new Error(`the page ${page.component} shows nothing`);
  });
  // the router tells of the first page of a document only, and the page counts it among those it has shown
  if (drawn) await act(async () => void document.dispatchEvent(new CustomEvent("inertia:navigate", { detail: { page: shown, type: "initial" } })));
  drawn = true;
  const answered = () => act(async () => void (await Promise.allSettled(answers)));
  return { sent, answer: (next) => (how = next), user: userEvent.setup({ delay: null }), answered };
}

/** Takes the open page down. */
export function closePage(): void {
  // the router lives as long as the file: a visit that is still on its way would put its page over that of the next test
  router.cancelAll();
  const end = stop;
  stop = null;
  if (end) act(end);
  for (const off of unwatch.splice(0)) off();
  visits = 0;
  document.body.replaceChildren();
  document.documentElement.removeAttribute("data-theme");
  localStorage.clear();
  sessionStorage.clear();
  // the number of rows of a list, which the next test would read
  document.cookie = "LEDGER_ADMIN_ROWS=; Path=/; Max-Age=0";
}

/**
 * Every visit has ended and nothing is drawn as busy any more. A refusal is on the screen before its visit has ended, and until
 * then the form stays busy: what its way out does is only certain after this. `aria-busy` alone does not tell, as it can be
 * looked for before the form that was sent has been drawn as busy.
 */
export const settled = () =>
  waitFor(() => {
    if (visits > 0 || document.querySelector('[aria-busy="true"]')) throw new Error("the page is still busy");
  });

// An Enter just after a composition is told by the times of the two events, so both get times of their own: the time that the
// runner takes between them says nothing.
const COMPOSED_AT = 1_000;
function at(event: Event, time: number): Event {
  Object.defineProperty(event, "timeStamp", { value: time });
  return event;
}

/** A composition of an input method that ends in `field`. */
export const endComposition = (field: Element) => fireEvent(field, at(createEvent.compositionEnd(field), COMPOSED_AT));

/** Enter in `field`, `after` milliseconds after the composition that ended there; false when it was held back. */
export const enterAfterComposition = (field: Element, after: number) =>
  fireEvent(field, at(createEvent.keyDown(field, { key: "Enter" }), COMPOSED_AT + after));

/** The dialog that is open, by its name. */
export const dialog = (name?: string | RegExp) => screen.findByRole("dialog", name === undefined ? undefined : { name });

/** The button of a filter of several values: its name stands on it, alone or before what is chosen. */
export const severalFilter = (name: string, scope: Pick<typeof screen, "getByRole"> = screen) =>
  scope.getByRole("button", { name: new RegExp(`^${name}(:|$)`) });

/** Opens the list of such a filter, presses the choices with these words in their order and closes the list again. */
export async function choose(user: Opened["user"], filter: HTMLElement, ...words: string[]) {
  await user.click(filter);
  const list = await screen.findByRole("menu");
  // the choice without a value ("any") is a plain item of the list, the others have a mark
  for (const word of words)
    await user.click(within(list).getByRole(word === t("common.any") ? "menuitem" : "menuitemcheckbox", { name: word }));
  await user.keyboard("{Escape}");
  await waitFor(() => {
    if (screen.queryByRole("menu")) throw new Error("the list of choices is still open");
  });
}

/** Opens a part of a page by the tab with its name. */
export async function openPart(user: Opened["user"], name: string): Promise<HTMLElement> {
  await user.click(screen.getByRole("tab", { name: new RegExp(`^${name}`) }));
  const part = await screen.findByRole("tabpanel", { name: new RegExp(`^${name}`) });
  // the part before it leaves in the next frame; the parts inside this one, or the one around it, stay
  await waitFor(() => {
    if (screen.getAllByRole("tabpanel").some((other) => other !== part && !other.contains(part) && !part.contains(other)))
      throw new Error("the part before it is still there");
  });
  return part;
}

/** A named text or list inside a part, by the tab inside the part with its name when the part has several of them. */
export async function openText(user: Opened["user"], name: string): Promise<HTMLElement> {
  const main = screen.getByRole("main");
  const tab = within(main).queryAllByRole("tab", { name: new RegExp(`^${name}`) }).at(-1);
  if (tab && tab.getAttribute("aria-selected") !== "true") await user.click(tab);
  return within(main).findByRole("region", { name });
}

/** Everything `scope` holds behind its tabs: each tab is opened in turn, and what it showed is gathered. */
export async function allTabs(user: Opened["user"], scope: HTMLElement): Promise<{ text: string; hrefs: (string | null)[] }> {
  let text = scope.textContent ?? "";
  const hrefs = within(scope).queryAllByRole("link").map((link) => link.getAttribute("href"));
  for (const tab of within(scope).queryAllByRole("tab")) {
    await user.click(tab);
    text += scope.textContent ?? "";
    hrefs.push(...within(scope).queryAllByRole("link").map((link) => link.getAttribute("href")));
  }
  return { text, hrefs };
}

/** Opens what belongs to a record by the button with its name, which leads to a popup. */
export async function openPanel(user: Opened["user"], name: string): Promise<HTMLElement> {
  await user.click(screen.getByRole("button", { name: new RegExp(`^${name}`) }));
  return dialog(name);
}

export async function closeDialog(user: Opened["user"]): Promise<void> {
  await user.keyboard("{Escape}");
  await waitFor(() => {
    if (screen.queryByRole("dialog")) throw new Error("the dialog is still open");
  });
}

/** Opens a row of a list that leads to a popup, by the name of the row. */
export async function openRow(user: Opened["user"], name: string | RegExp): Promise<HTMLElement> {
  const button = screen
    .getAllByRole("button", { name })
    .find((one) => one.getAttribute("aria-haspopup") === "dialog" && one.closest("tr, li"));
  if (!button) throw new Error(`there is no row ${name} that opens a popup`);
  await user.click(button);
  return screen.findByRole("dialog");
}

export type Reply = Awaited<ReturnType<Parameters<Opened["answer"]>[0]>>;

/** An answer of the server that the test gives when it is ready. */
export function held() {
  let release!: (reply: Reply) => void;
  const reply = new Promise<Reply>((resolve) => (release = resolve));
  return { reply, release };
}

/** The page with some of its properties replaced. */
export const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });

/** The action of the head of the page, which stands on the page or in its menu. */
export async function headAction(user: Opened["user"], name: string) {
  const button = screen.queryByRole("button", { name });
  if (button) return user.click(button);
  await user.click(screen.getAllByRole("button", { name: t("ui.more") })[0]!);
  await user.click(await screen.findByRole("menuitem", { name }));
}

/** Takes the first action named `name` in `scope`: a button of its own when it is the only one, else an item of the first menu. */
export async function takeAction(user: Opened["user"], scope: HTMLElement, name: string) {
  const [direct] = within(scope).queryAllByRole("button", { name });
  if (direct) return user.click(direct);
  await user.click(within(scope).getAllByRole("button", { name: t("ui.more") })[0]!);
  await user.click(await screen.findByRole("menuitem", { name }));
}

/** The row that holds `text`. */
export function rowOf(text: string): HTMLElement {
  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(text, { exact: true }));
  if (!row) throw new Error(`there is no row with ${text}`);
  return row;
}

/** Opens the menu of the row that holds `text`. */
export async function rowMenu(user: Opened["user"], text: string) {
  await user.click(within(rowOf(text)).getByRole("button", { name: t("ui.more") }));
}

/** Opens the menu of the row that holds `text` and takes one of its actions. */
export async function rowAction(user: Opened["user"], text: string, action: string) {
  await takeAction(user, rowOf(text), action);
}

/** Closes a dialog with typed input and discards it. */
export async function discardDialog(user: Opened["user"], box: HTMLElement): Promise<void> {
  await settled();
  await user.click(within(box).getByRole("button", { name: t("common.close") }));
  await user.click(await screen.findByRole("button", { name: t("modal.dirtyDiscard") }));
  await waitFor(() => {
    if (screen.queryByRole("dialog")) throw new Error("the dialog is still open");
  });
}

/** Lays a list out as a browser would: each shown column takes 100 pixels and the box of a table has 500. */
export function columnsOfAHundredPixels(): void {
  const width = (element: HTMLElement) =>
    element instanceof HTMLTableElement
      ? element.querySelectorAll("thead th:not([aria-hidden])").length * 100
      : element.querySelector(":scope > table")
        ? 500
        : 0;
  vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockImplementation(function (this: HTMLElement) {
    return width(this);
  });
  vi.spyOn(HTMLElement.prototype, "clientWidth", "get").mockImplementation(function (this: HTMLElement) {
    return width(this);
  });
}
