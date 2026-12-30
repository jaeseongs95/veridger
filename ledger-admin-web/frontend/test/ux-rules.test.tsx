// SPDX-License-Identifier: AGPL-3.0-or-later
// The rules of use that hold on every screen. The screens are the ones of the page registry (src/pages), each opened with the
// samples of its data, so that a new page is looked at without being named here.
import { act, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { openPage, type Opened, type PageData, sample } from "./page";

veridgerKind("UNIT");

const LONG = 600_000;

const fileName = (path: string, ending: string) => path.slice(path.lastIndexOf("/") + 1, -ending.length);
const REGISTERED = [...new Set(Object.keys(import.meta.glob("../src/pages/{phone,tablet,desktop,shared}/*.tsx")).map((path) => fileName(path, ".tsx")))];
const SAMPLES = Object.keys(import.meta.glob("./pages/*.json")).map((path) => fileName(path, ".json"));

interface Screen {
  name: string;
  page: PageData;
}

/** Every sample, and data for the two entry pages that have none. A registered page without a screen fails the test that asks. */
async function screens(): Promise<Screen[]> {
  const all: Screen[] = await Promise.all(SAMPLES.map(async (name) => ({ name, page: await sample(name) })));
  const consent = await sample("oauth-consent");
  all.push(
    { name: "oauth-entry", page: { component: "oauth-entry", url: "/oauth/authorize", props: { ...consent.props, consentHref: "/oauth/authorize/consent?client_id=x" } } },
    { name: "oauth-ready", page: { component: "oauth-ready", url: "/oauth/ready", props: { completeHref: "#done" } } },
  );
  expect(REGISTERED.filter((component) => !all.some((one) => one.page.component === component)), "registered pages without a screen to look at").toEqual([]);
  return all;
}

const main = () => screen.getByRole("main");
/** What is on the screen now: not in a part that is kept hidden or is leaving. */
const shown = <T extends Element>(scope: Element, selector: string): T[] => [...scope.querySelectorAll<T>(selector)].filter((one) => !one.closest("[hidden], [inert], [data-ending-style]"));
const nameOf = (element: Element) => (element.getAttribute("aria-label") ?? element.textContent ?? "").replace(/\s+/g, " ").trim();
const frames = () => act(() => new Promise<void>((done) => requestAnimationFrame(() => requestAnimationFrame(() => done()))));

async function choosePart(user: Opened["user"], words: string): Promise<boolean> {
  const tab = shown<HTMLElement>(main(), "[role=tab]").find((one) => one.textContent === words);
  if (!tab) return false;
  await user.click(tab);
  await frames();
  return true;
}

/** Looks at the screen, then at each of its tabs in turn, also the ones inside a tab; `path` are the tabs pressed to get there. */
async function eachPart(user: Opened["user"], look: (path: string[]) => Promise<void> | void): Promise<void> {
  const path: string[] = [];
  await look([]);
  for (;;) {
    const next = shown(main(), "[role=tab]").find((tab) => !path.includes(tab.textContent!));
    if (!next) return;
    path.push(next.textContent!);
    expect(await choosePart(user, path.at(-1)!)).toBe(true);
    await look([...path]);
  }
}

/** Something that can be pressed on a screen: a button of its own, or an item of the menu behind the button number `menu`. */
interface Trigger {
  path: string[];
  menu: number | null;
  name: string;
}

const MENU_BUTTON = 'button[aria-haspopup="menu"]:not(:disabled)';
/** Items that lead to another address are links and are left out. */
const ITEM = '[role=menuitem]:not(a):not([aria-disabled="true"])';

/** The buttons and menu items of a screen that `wanted` takes, each once: the rows of a list repeat the same ones. */
async function triggers(user: Opened["user"], wanted: (element: Element) => boolean): Promise<Trigger[]> {
  const found = new Map<string, Trigger>();
  const add = (one: Trigger) => {
    // the name after a colon says which row the control belongs to
    const key = `${one.menu === null ? "button" : "item"} ${one.name.split(":")[0]}`;
    if (!found.has(key)) found.set(key, one);
  };
  await eachPart(user, async (path) => {
    for (const button of shown(main(), "button:not(:disabled):not([role=tab])")) {
      if (!button.hasAttribute("aria-haspopup") || button.getAttribute("aria-haspopup") === "dialog") {
        if (wanted(button)) add({ path, menu: null, name: nameOf(button) });
      }
    }
    const menus = shown(main(), MENU_BUTTON).length;
    for (let menu = 0; menu < menus; menu += 1) {
      await user.click(shown<HTMLElement>(main(), MENU_BUTTON)[menu]!);
      const list = await screen.findByRole("menu");
      for (const item of list.querySelectorAll(ITEM)) if (wanted(item)) add({ path, menu, name: nameOf(item) });
      await user.keyboard("{Escape}");
      await waitFor(() => expect(screen.queryByRole("menu")).toBeNull());
    }
  });
  return [...found.values()];
}

/** Opens the screen anew and presses the trigger on it. */
async function press(one: Screen, trigger: Trigger): Promise<Opened> {
  const opened = await openPage(one.page);
  for (const part of trigger.path) await choosePart(opened.user, part);
  if (trigger.menu === null) {
    const button = shown<HTMLElement>(main(), "button:not(:disabled)").find((element) => nameOf(element) === trigger.name);
    expect(button, `${one.name}: the button ${trigger.name}`).toBeDefined();
    await opened.user.click(button!);
  } else {
    await opened.user.click(shown<HTMLElement>(main(), MENU_BUTTON)[trigger.menu]!);
    const item = [...(await screen.findByRole("menu")).querySelectorAll<HTMLElement>(ITEM)].find((element) => nameOf(element) === trigger.name);
    expect(item, `${one.name}: the menu item ${trigger.name}`).toBeDefined();
    await opened.user.click(item!);
  }
  await frames();
  return opened;
}

const QUESTION = '[role=alertdialog], [role=dialog][aria-modal="true"]';
const writes = (opened: Opened) => opened.sent.filter((request) => request.method !== "GET").map((request) => `${request.method} ${request.url}`);

test(
  "on every screen a control that destroys something asks first: pressing it opens a dialog and writes nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8684", async () => {
    const wrong: string[] = [];
    let pressed = 0;
    for (const one of await screens()) {
      const { user } = await openPage(one.page);
      for (const trigger of await triggers(user, (element) => element.hasAttribute("data-danger"))) {
        const opened = await press(one, trigger);
        pressed += 1;
        if (writes(opened).length > 0) wrong.push(`${one.name}: "${trigger.name}" sends ${writes(opened).join(", ")}`);
        if (!document.querySelector(QUESTION)) wrong.push(`${one.name}: "${trigger.name}" asks nothing`);
      }
    }
    expect(pressed).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);

const NOTHING = "zzzz-no-such-row";
const emptyStates = () => shown(main(), "[data-empty]").length;
const resets = () => [...within(main()).queryAllByRole("button", { name: t("common.resetFilters") }), ...within(main()).queryAllByRole("link", { name: t("common.resetFilters") })];

/** Lists that the browser narrows offer their search only when they are long: their samples are made longer. */
const LONG_LISTS: Record<string, [list: string, keys: string[]][]> = {
  sessions: [["activeSessions", ["familyId", "shortId"]]],
  "project-attributes": [["definitions", ["name"]]],
  "rule-sets": [["sharedSets", ["setCode"]]],
  "project-ci": [["ciTokens", ["id"]], ["oidcPolicies", ["id"]]],
  "oauth-ci": [["ciTokens", ["id"]], ["ciTrustPolicies", ["id"]]],
  "rules-proposals": [["pendingProposals", ["proposalId"]], ["decidedProposals", ["proposalId"]]],
  "rules-acks": [["acks", ["authorId"]]],
  "rules-violations": [["violations", ["ruleId"]]],
};

function lengthened(one: Screen): PageData {
  const props = { ...one.page.props };
  for (const [list, keys] of LONG_LISTS[one.name] ?? []) {
    const rows = props[list] as Record<string, unknown>[];
    expect(rows.length, `${one.name}: ${list}`).toBeGreaterThan(0);
    props[list] = Array.from({ length: 12 }, (_, index) => {
      const row = structuredClone(rows[index % rows.length]!);
      for (const key of keys) row[key] = `${String(row[key])}-${index}`;
      return row;
    });
  }
  return { ...one.page, props };
}

/** The data of a filtered list of the server with no row left, or nothing when the screen has no such list. */
function filteredOut(page: PageData): PageData | null {
  const props = page.props as { filter?: object; page?: { items?: unknown[] }; rows?: unknown[]; resultsPage?: { items: unknown[] } };
  if (!props.filter || !(props.page?.items || props.rows || props.resultsPage)) return null;
  return {
    ...page,
    props: {
      ...page.props,
      hasFilters: true,
      narrowed: true,
      q: NOTHING,
      matchingCount: 0,
      ...(props.page?.items && { page: { ...props.page, items: [], matchingCount: 0, truncated: false, nextCursor: null } }),
      ...(props.rows && { rows: [] }),
      ...(props.resultsPage && { resultsPage: { ...props.resultsPage, items: [], matchingCount: 0 } }),
    },
  };
}

test(
  "on every screen a filtered list that is empty says so and offers to reset the filters, whether the server or the browser filters it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8685", async () => {
    const wrong: string[] = [];
    const server = new Set<string>();
    const browser = new Set<string>();
    for (const one of await screens()) {
      const none = filteredOut(one.page);
      if (none) {
        const { user } = await openPage(none);
        await eachPart(user, () => {
          if (emptyStates() === 0) return;
          server.add(one.name);
          if (resets().length === 0) wrong.push(`${one.name}: the filtered empty list offers no reset`);
        });
      }

      const { user } = await openPage(lengthened(one));
      await eachPart(user, async () => {
        const boxes = shown(main(), "search input").length;
        for (let box = 0; box < boxes; box += 1) {
          const input = () => shown<HTMLInputElement>(main(), "search input")[box]!;
          const before = emptyStates();
          await user.type(input(), NOTHING);
          // a search that the server answers changes nothing before Enter
          if (emptyStates() > before) {
            browser.add(one.name);
            // the way back stands in the empty list itself
            const reset = shown<HTMLElement>(main(), "[data-empty]")
              .map((empty) => within(empty).queryByRole("button", { name: t("common.resetFilters") }))
              .find((button) => button !== null);
            if (!reset) wrong.push(`${one.name}: the narrowed empty list offers no reset`);
            else {
              await user.click(reset);
              if (emptyStates() !== before || input().value !== "") wrong.push(`${one.name}: the reset does not bring the list back`);
            }
          }
          await user.clear(input());
        }
      });
    }
    expect([...server]).toEqual(expect.arrayContaining(["issues", "tasks", "specs", "adrs", "verifications", "reviews", "deliverables", "history", "tests", "grants"]));
    expect([...browser]).toEqual(expect.arrayContaining(["codes", "projects", "milestones", ...Object.keys(LONG_LISTS)]));
    expect(wrong).toEqual([]);
  }),
  LONG,
);

/** The fields that a form sends and that a person types into; a search inside a form has no name. */
const TYPED = 'input[name]:is(:not([type]), [type=text], [type=password], [type=number]):not([readonly], :disabled), textarea[name]:not([readonly], :disabled)';

const question = () => screen.queryByRole("alertdialog", { name: t("modal.dirtyMessage") });

test(
  "on every screen leaving a form with typed input asks first: a dialog that is closed with Escape, and a form of a page that is cancelled",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8686", async () => {
    const wrong: string[] = [];
    let dialogs = 0;
    let pages = 0;
    for (const one of await screens()) {
      const { user } = await openPage(one.page);

      const forms = shown(main(), "form").filter((form) => form.querySelector(TYPED));
      for (const form of forms) {
        const scope = within(form as HTMLElement);
        const cancel = scope.queryByRole("button", { name: t("common.cancel") }) ?? scope.queryByRole("link", { name: t("common.cancel") });
        if (!cancel) continue;
        pages += 1;
        await user.type(form.querySelector<HTMLElement>(TYPED)!, "1");
        await user.click(cancel);
        await frames();
        if (!question()) wrong.push(`${one.name}: Cancel of the form of the page does not ask`);
      }

      await openPage(one.page);
      // what destroys something is asked about by its own dialog, whose reason is typed input as well
      for (const trigger of await triggers(user, () => true)) {
        const opened = await press(one, trigger);
        const field = document.querySelector<HTMLElement>(`[role=dialog][aria-modal="true"] form :is(${TYPED})`);
        if (!field) continue;
        dialogs += 1;
        await opened.user.type(field, "1");
        await opened.user.keyboard("{Escape}");
        await frames();
        if (!question()) wrong.push(`${one.name}: the dialog of "${trigger.name}" closes over typed input`);
      }
    }
    expect(dialogs).toBeGreaterThan(0);
    expect(pages).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);

/** Tabs that choose a kind of record inside what the screen measures: the menu item of the same name leads to all records. */
const KIND_TABS: Record<string, string[]> = {
  overview: ["nav.issues", "nav.specs", "nav.tasks"],
  coverage: ["nav.issues", "nav.specs", "nav.tasks"],
};

const escaped = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
/** A name, with or without a count after it. */
const named = (name: string) => new RegExp(`^${escaped(name)}(\\s*[\\d,.]+.*)?$`);
const pathOf = (link: Element) => new URL(link.getAttribute("href")!, "http://console.test").pathname;

test(
  "on no screen a tab and an item of the menu with the same name are two ways to the same thing, in both languages",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8687", async () => {
    const wrong: string[] = [];
    let compared = 0;
    for (const locale of ["en", "ko"] as const) {
      for (const one of await screens()) {
        const { user } = await openPage(one.page, { app: { locale } });
        const menu = screen.queryByRole("navigation", { name: t("nav.label") });
        // the pages before the console have no menu
        if (!menu) continue;
        const items = within(menu)
          .getAllByRole("link")
          .map((link) => ({ name: (link.textContent ?? "").replace(/[\d,]+$/, "").trim(), path: pathOf(link) }))
          .filter((item) => item.name !== "");
        const allowed = (KIND_TABS[one.page.component] ?? []).map((key) => t(key));
        await eachPart(user, () => {
          for (const tab of shown(main(), "[role=tab]")) {
            compared += 1;
            const item = items.find((entry) => named(entry.name).test(tab.textContent!.trim()));
            if (item && !allowed.includes(item.name)) wrong.push(`${one.name} (${locale}): the tab "${tab.textContent}" repeats the menu item "${item.name}"`);
          }
          // a tab that is a link is a second way when it leads where the menu item of its name leads
          for (const tab of shown(main(), "nav a[href]")) {
            compared += 1;
            const item = items.find((entry) => named(entry.name).test((tab.textContent ?? "").trim()));
            if (item && pathOf(tab) === item.path) wrong.push(`${one.name} (${locale}): the tab "${tab.textContent}" leads where the menu item does`);
          }
        });
      }
    }
    expect(compared).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);

/** The words that are seen: without what is hidden from the eye and what is a mere sign. */
function seen(element: Element): string {
  const copy = element.cloneNode(true) as Element;
  copy.querySelectorAll('[aria-hidden="true"], .sr-only, svg').forEach((hidden) => hidden.remove());
  return (copy.textContent ?? "").trim();
}

/** The name that a control without seen words still has for a screen reader. */
function told(element: Element): string {
  const by = (element.getAttribute("aria-labelledby") ?? "")
    .split(" ")
    .map((id) => document.getElementById(id)?.textContent ?? "")
    .join(" ");
  const hidden = [...element.querySelectorAll(".sr-only, img[alt], svg > title")].map((part) => part.getAttribute("alt") ?? part.textContent ?? "").join(" ");
  return [by, element.getAttribute("aria-label"), hidden, element.getAttribute("title")].join(" ").trim();
}

test(
  "on every screen a button or link that shows only a sign has a name for a screen reader",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8688", async () => {
    const wrong: string[] = [];
    let signs = 0;
    for (const device of ["desktop", "tablet", "phone"] as const) {
      for (const one of await screens()) {
        const { user } = await openPage(one.page, { device });
        await eachPart(user, () => {
          // the whole document: the bars and the menu of the frame stand outside the main part
          for (const control of shown(document.body, "button, a[href], summary, [role=button]")) {
            if (control.closest('[aria-hidden="true"]') || seen(control) !== "") continue;
            signs += 1;
            if (told(control) === "") wrong.push(`${one.name} (${device}): ${control.outerHTML.slice(0, 160)}`);
          }
        });
      }
    }
    expect(signs).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);
