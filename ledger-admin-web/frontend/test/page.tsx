// SPDX-License-Identifier: AGPL-3.0-or-later
// Opens a page of the console as the browser does: from the data that the server put into the document, against a stand-in server.
import { http } from "@inertiajs/react";
import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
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

/** The data of a page as the server of the example projects gave it (`test/pages`); each call gives a copy of its own. */
export async function sample(name: string): Promise<PageData> {
  const load = PAGES[`./pages/${name}.json`];
  if (!load) throw new Error(`there is no sample of the page ${name}`);
  return structuredClone(await load());
}

const full = (page: PageData, info: Partial<AppInfo>) => ({ errors: {}, version: VERSION, clearHistory: false, encryptHistory: false, ...page, props: { errors: {}, ...page.props, app: { ...app, ...info } } });

function fieldsOf(data: unknown): Sent["form"] {
  const form: Sent["form"] = {};
  const entries = data instanceof FormData ? [...data.entries()].map(([name, value]): [string, string] => [name, String(value)]) : [...new URLSearchParams(typeof data === "string" ? data : "")];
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
}

/**
 * Opens a page, given as the name of a sample or as its data. `props` replaces properties of the page, `app` what every page is
 * told; the language is English unless `app.locale` says otherwise.
 */
export async function openPage(what: string | PageData, options: { device?: Device; props?: Props; app?: Partial<AppInfo> } = {}): Promise<Opened> {
  closePage();
  const page = typeof what === "string" ? await sample(what) : what;
  const info = { ...options.app, device: options.device ?? "desktop" };
  const shown = full({ ...page, props: { ...page.props, ...options.props } }, info);
  const sent: Sent[] = [];
  let how: (request: Sent) => Answer | Promise<Answer> = () => ({ page: shown });
  http.setClient({
    async request(config) {
      const ready = await http.processRequest(config);
      const headers = Object.fromEntries(Object.entries(ready.headers ?? {}).map(([name, value]) => [name, String(value)]));
      const request = { method: ready.method.toUpperCase(), url: ready.url.replace(location.origin, ""), headers, form: fieldsOf(ready.data) };
      sent.push(request);
      const answer = await how(request);
      const body = answer.page ? JSON.stringify(full(answer.page, info)) : (answer.body ?? "");
      return http.processResponse({ status: answer.status ?? 200, data: body, headers: { ...(answer.page && { "x-inertia": "true", "content-type": "application/json" }), ...answer.headers } });
    },
  });
  window.history.replaceState(null, "", shown.url);
  const data = document.createElement("script");
  data.type = "application/json";
  data.dataset.page = "app";
  data.textContent = JSON.stringify(shown);
  const root = document.createElement("div");
  root.id = "app";
  document.body.replaceChildren(data, root);
  await act(async () => {
    stop = await start();
  });
  await waitFor(() => {
    if (root.childElementCount === 0) throw new Error(`the page ${page.component} shows nothing`);
  });
  return { sent, answer: (next) => (how = next), user: userEvent.setup({ delay: null }) };
}

/** Takes the open page down. */
export function closePage(): void {
  const end = stop;
  stop = null;
  if (end) act(end);
  document.body.replaceChildren();
  document.documentElement.removeAttribute("data-theme");
  localStorage.clear();
  sessionStorage.clear();
}

/** The dialog that is open, by its name. */
export const dialog = (name?: string | RegExp) => screen.findByRole("dialog", name === undefined ? undefined : { name });

/** Opens a part of a page by the tab with its name. */
export async function openPart(user: Opened["user"], name: string): Promise<HTMLElement> {
  await user.click(screen.getByRole("tab", { name: new RegExp(`^${name}`) }));
  const part = await screen.findByRole("tabpanel", { name: new RegExp(`^${name}`) });
  // the part before it leaves in the next frame
  await waitFor(() => {
    if (screen.getAllByRole("tabpanel").length > 1) throw new Error("the part before it is still there");
  });
  return part;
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
  const button = screen.getAllByRole("button", { name }).find((one) => one.getAttribute("aria-haspopup") === "dialog" && one.closest("tr, li"));
  if (!button) throw new Error(`there is no row ${name} that opens a popup`);
  await user.click(button);
  return screen.findByRole("dialog");
}
