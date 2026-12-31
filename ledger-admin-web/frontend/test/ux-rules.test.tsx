// SPDX-License-Identifier: AGPL-3.0-or-later
// The rules of use that hold on every screen. The screens are the ones of the page registry (src/pages), each opened with the
// samples of its data, so that a new page is looked at without being named here. Each device has a test project of its own
// (vite.config.ts) that runs this file, so that the walks of the devices run at the same time.
import { act, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import { openPage, type Opened, type PageData, sample } from "./page";

/** Every screen is opened many times on each device. */
const LONG = 1_800_000;

const fileName = (path: string, ending: string) => path.slice(path.lastIndexOf("/") + 1, -ending.length);
const REGISTERED = [...new Set(Object.keys(import.meta.glob("../src/pages/{phone,tablet,desktop,shared}/*.tsx")).map((path) => fileName(path, ".tsx")))];
const SAMPLES = Object.keys(import.meta.glob("./pages/*.json")).map((path) => fileName(path, ".json"));

/**
 * A screen or an open dialog that the walk stands on, from where it goes into one action after another. Its page stays open
 * between them: it is drawn again only when closing what an action opened does not leave the screen as it was.
 */
interface Place {
  /** The actions that led here from the screen. */
  chain: Trigger[];
  opened: Opened | null;
  mark: string;
}

/** The page that is on the screen; opening another one takes it away. */
let standing: Opened | null = null;
async function draw(...what: Parameters<typeof openPage>): Promise<Opened> {
  standing = await openPage(...what);
  return standing;
}

/** What a person could tell two states of the screen apart by: the elements, what is typed or chosen, and what the browser keeps. */
function sight(): string {
  const fields = [...document.querySelectorAll<HTMLInputElement>("input, textarea, select")].map((field) => `${field.value}:${field.checked}`);
  return JSON.stringify([document.body.innerHTML, fields, { ...localStorage }, location.href]);
}

/** The page at the place: the one that is open when what was opened from there closes again, and otherwise a new one. */
async function standAt(place: Place, page: PageData, device: Device): Promise<Opened> {
  if (place.opened && place.opened === standing) {
    // a question first, then the dialog under it
    for (let step = 0; step < 4 && sight() !== place.mark; step += 1) {
      const discard = screen.queryByRole("button", { name: t("modal.dirtyDiscard") });
      // with nothing left to close, the page is still putting itself back: what was behind a dialog is inert a little longer
      if (discard) await place.opened.user.click(discard);
      else if (dialogs().length > 0 || screen.queryByRole("menu")) await place.opened.user.keyboard("{Escape}");
      await frames();
    }
    if (sight() === place.mark) return place.opened;
  }
  const opened = await draw(page, { device });
  for (const step of place.chain) await press(opened.user, `${page.component} (${device})`, step);
  place.opened = opened;
  place.mark = sight();
  return opened;
}

interface Screen {
  name: string;
  page: PageData;
}

/** Every sample, and data for the two entry pages that have none. A registered page without a screen fails the test that asks. */
async function screens(): Promise<Screen[]> {
  const all: Screen[] = await Promise.all(SAMPLES.map(async (name) => ({ name, page: await sample(name) })));
  const consent = await sample("oauth-consent");
  // a phone shows the groups of the codes first; the codes and what is done with them are at the address of a group
  all.push({ name: "codes", page: { ...(await sample("codes")), url: "/codes?group=ALL" } });
  all.push(
    { name: "oauth-entry", page: { component: "oauth-entry", url: "/oauth/authorize", props: { ...consent.props, consentHref: "/oauth/authorize/consent?client_id=x" } } },
    { name: "oauth-ready", page: { component: "oauth-ready", url: "/oauth/ready", props: { completeHref: "#done" } } },
  );
  expect(REGISTERED.filter((component) => !all.some((one) => one.page.component === component)), "registered pages without a screen to look at").toEqual([]);
  return all;
}

/** The open dialogs, the newest one last. */
const dialogs = () => [...document.querySelectorAll<HTMLElement>('[role=dialog][aria-modal="true"], [role=alertdialog]')].filter((one) => !one.closest("[data-ending-style]"));
/** Where the reader is: an open modal dialog hides the main part from a screen reader, so its parts are those of the dialog. */
const main = () => dialogs().at(-1) ?? screen.getByRole("main");
/** What is on the screen now: not in a part that is kept hidden or is leaving. */
const shown = <T extends Element>(scope: Element, selector: string): T[] => [...scope.querySelectorAll<T>(selector)].filter((one) => !one.closest("[hidden], [inert], [data-ending-style]"));
const nameOf = (element: Element) => (element.getAttribute("aria-label") ?? element.textContent ?? "").replace(/\s+/g, " ").trim();
/** The head of a phone stands before the main part and holds the other actions of the page, beside the search and the switch of the project. */
function headControls(selector: string): HTMLElement[] {
  const head = dialogs().length > 0 ? null : screen.getByRole("main").previousElementSibling;
  if (head?.tagName !== "HEADER") return [];
  return shown<HTMLElement>(head, selector).filter((control) => nameOf(control) !== t("ui.find") && !nameOf(control).startsWith(t("ui.switchProject")));
}
/** What can be pressed where the reader is: in the open dialog, or on the page with the actions of its head. */
const controls = <T extends HTMLElement>(selector: string): T[] => [...(headControls(selector) as T[]), ...shown<T>(main(), selector)];
/**
 * jsdom gives a frame every 16 ms, and a walk waits for thousands of them. Here a frame is the next turn of the event loop: what asked for one
 * still runs in the order in which it asked.
 */
function quickFrames() {
  let last = 0;
  const cancelled = new Set<number>();
  window.requestAnimationFrame = (callback) => {
    const id = (last += 1);
    setImmediate(() => {
      if (!cancelled.delete(id)) callback(performance.now());
    });
    return id;
  };
  window.cancelAnimationFrame = (id) => {
    cancelled.add(id);
  };
}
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

const NOTHING = "zzzz-no-such-row";
type Row = Record<string, unknown>;

/** The ways back from a narrowed list, by the words that the pages give them. */
const resetsIn = (scope: HTMLElement) =>
  [t("common.resetFilters"), t("milestones.none.reset")].flatMap((name) => [...within(scope).queryAllByRole("button", { name }), ...within(scope).queryAllByRole("link", { name })]);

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

const repeated = (rows: Row[], keys: string[], length: number): Row[] =>
  Array.from({ length }, (_, index) => {
    const row = structuredClone(rows[index % rows.length]!);
    for (const key of keys) row[key] = `${String(row[key])}-${index}`;
    return row;
  });

/**
 * The sample with what it lacks to show every way of the screen: long lists for the searches of the browser, and the rows that
 * can be destroyed where the sample has none.
 */
function filled(one: Screen): PageData {
  const props: Row = { ...one.page.props };
  for (const [list, keys] of LONG_LISTS[one.name] ?? []) {
    const rows = props[list] as Row[];
    expect(rows.length, `${one.name}: ${list}`).toBeGreaterThan(0);
    props[list] = repeated(rows, keys, 12);
  }
  if (one.page.component === "grants") {
    const preset = { id: "p", name: "Preset", description: "Writes documents", scopes: ["read", "verify"], defaultExpiryDays: 30, version: 3, hasSensitiveScopes: true };
    props.presets = repeated([preset], ["id", "name"], 12);
    const detail = props.sessionDetail as { card: { projects: Row[] } } | null;
    if (detail) props.sessionDetail = { ...detail, card: { ...detail.card, projects: repeated(detail.card.projects, ["project"], 10) } };
  }
  if (one.page.component === "passkeys") {
    props.passkeys = repeated([{ credentialId: "c", label: "laptop", fingerprint: "fp", registeredAt: "2026-12-01T00:00:00Z" }], ["credentialId", "label"], 2);
  }
  if (one.page.component === "project-rules") props.availableSharedSets = [{ setCode: "MORE", name: "More" }];
  return { ...one.page, props };
}

/** The fields that a form sends and that a person types into; a search inside a form has no name. */
const TYPED = 'input[name]:is(:not([type]), [type=text], [type=password], [type=number]):not([readonly], :disabled), textarea[name]:not([readonly], :disabled)';
/** What a form can lose besides typed text. */
const CHOSEN = "input[name]:is([type=checkbox], [type=radio]):not(:checked, :disabled), select[name]:not(:disabled)";

const fieldIn = (scope: Element) => shown<HTMLElement>(scope, `form :is(${TYPED})`)[0] ?? shown<HTMLElement>(scope, `form :is(${CHOSEN})`)[0];

async function change(user: Opened["user"], field: HTMLElement) {
  if (field instanceof HTMLSelectElement) {
    const other = [...field.options].find((option) => option.value !== field.value && !option.disabled);
    if (other) await user.selectOptions(field, other);
  } else if (field.matches("[type=checkbox], [type=radio]")) await user.click(field);
  else await user.type(field, "1");
}

const question = () => screen.queryByRole("alertdialog", { name: t("modal.dirtyMessage") });
const cancels = () => screen.queryAllByRole("button", { name: t("common.cancel") });

async function keep(user: Opened["user"]) {
  await user.click(screen.getByRole("button", { name: t("modal.dirtyKeep") }));
  await frames();
}

/** Something that can be pressed: a button of its own, or an item of the menu behind the button number `menu`. */
interface Trigger {
  path: string[];
  menu: number | null;
  name: string;
  /** A row of the list is selected first, which enables the action on the selected rows. */
  select: boolean;
  destroys: boolean;
}

const MENU_BUTTON = 'button[aria-haspopup="menu"]:not(:disabled)';
/** Items that lead to another address are links and are left out. */
const ITEM = '[role=menuitem]:not(a):not([aria-disabled="true"])';
/** The words of the texts of the actions that take something away, so that an action without its mark is found too. */
const DESTRUCTIVE = /\b(delete|remove|revoke|unlink|retire|discard|deactivate|purge|prune|retract|reject|withdraw|take back|end connection|sign out)\b/i;
const destroys = (element: Element) => element.hasAttribute("data-danger") || DESTRUCTIVE.test(nameOf(element).split(":")[0]!);
const SELECTION = "tbody input[type=checkbox], li input[type=checkbox]";

/** The buttons and menu items of the screen or of the open dialog, each once: the rows of a list repeat the same ones. */
async function triggers(user: Opened["user"], wrong: (words: string) => void, look: () => Promise<void>): Promise<Trigger[]> {
  const found = new Map<string, Trigger>();
  const inDialog = dialogs().length > 0;
  await eachPart(user, async (path) => {
    await look();
    let select = false;
    const disabled = () => (inDialog ? [] : shown(main(), "button:disabled").filter(destroys));
    if (disabled().length > 0) {
      const box = shown<HTMLElement>(main(), SELECTION)[0];
      if (box) {
        await user.click(box);
        select = true;
      }
      for (const button of disabled()) wrong(`"${nameOf(button)}" is never enabled, so what it asks is not known`);
    }
    const add = (element: Element, menu: number | null) => {
      const name = nameOf(element);
      // the name after a colon says which row the control belongs to
      const key = `${menu === null ? "button" : "item"} ${name.split(":")[0]}`;
      if (!found.has(key)) found.set(key, { path, menu, name, select, destroys: destroys(element) });
    };
    for (const button of controls<HTMLButtonElement>("button:not(:disabled):not([role=tab])")) {
      if (button.hasAttribute("aria-haspopup") && button.getAttribute("aria-haspopup") !== "dialog") continue;
      // closing and cancelling are looked at with the forms; a button that sends its form is the form itself
      const leaves = inDialog && [t("common.close"), t("common.cancel")].includes(nameOf(button));
      const sends = button.getAttribute("type") === "submit" && !destroys(button);
      if (!leaves && !sends) add(button, null);
    }
    const menus = controls(MENU_BUTTON).length;
    for (let menu = 0; menu < menus; menu += 1) {
      await user.click(controls(MENU_BUTTON)[menu]!);
      const list = await screen.findByRole("menu");
      for (const item of list.querySelectorAll(ITEM)) add(item, menu);
      await user.keyboard("{Escape}");
      await waitFor(() => expect(screen.queryByRole("menu")).toBeNull());
    }
  });
  return [...found.values()];
}

/** Presses the trigger on the screen or dialog that is open. */
async function press(user: Opened["user"], where: string, trigger: Trigger): Promise<void> {
  for (const part of trigger.path) expect(await choosePart(user, part), `${where}: the tab ${part}`).toBe(true);
  if (trigger.select) await user.click(shown<HTMLElement>(main(), SELECTION)[0]!);
  if (trigger.menu === null) {
    const button = controls("button:not(:disabled)").find((element) => nameOf(element) === trigger.name);
    expect(button, `${where}: the button ${trigger.name}`).toBeDefined();
    await user.click(button!);
  } else {
    await user.click(controls(MENU_BUTTON)[trigger.menu]!);
    const item = [...(await screen.findByRole("menu")).querySelectorAll<HTMLElement>(ITEM)].find((element) => nameOf(element) === trigger.name);
    expect(item, `${where}: the menu item ${trigger.name}`).toBeDefined();
    await user.click(item!);
  }
  await frames();
}

const writes = (opened: Opened, from: number) => opened.sent.slice(from).filter((request) => request.method !== "GET").map((request) => `${request.method} ${request.url}`);

/**
 * The rows of the lists on the screen; a choice of a form, a box or a radio that the form sends by its name, is no row of a
 * list. The box that selects a row has no name, and its row is one: the milestones have it on every row.
 */
const listRows = () => shown(main(), "tbody tr, li").filter((row) => !row.querySelector("input[name]:is([type=checkbox], [type=radio])")).length;

interface Looked {
  destroyed: string[];
  /** The screens on which an action that destroys something was pressed. */
  destroying: Set<string>;
  left: string[];
  dialogForms: number;
  pageForms: number;
  narrowed: string[];
  /** The screens with a search of the browser that left rows out. */
  searched: Set<string>;
}

/** A search that the browser answers: the list that it empties offers the way back, and that brings the rows back. */
async function searches(user: Opened["user"], where: string, name: string, looked: Looked) {
  const boxes = shown(main(), "search input").length;
  for (let box = 0; box < boxes; box += 1) {
    const input = () => shown<HTMLInputElement>(main(), "search input")[box];
    const before = listRows();
    await user.type(input()!, NOTHING);
    // a search that the server answers changes nothing before Enter
    if (listRows() < before) {
      looked.searched.add(name);
      const reset = shown<HTMLElement>(main(), "[data-empty]").flatMap(resetsIn)[0];
      if (!reset) looked.narrowed.push(`${where}: the narrowed empty list offers no reset`);
      else {
        await user.click(reset);
        if (listRows() !== before || input()?.value !== "") looked.narrowed.push(`${where}: the reset does not bring the list back`);
      }
    }
    const left = input();
    // without its box the person cannot take the words back, and the boxes after it cannot be looked at
    if (!left) {
      looked.narrowed.push(`${where}: the search takes its own box away`);
      return;
    }
    await user.clear(left);
  }
}

/**
 * What was typed into a form of the open dialog is not lost: Escape asks first, and each Cancel either asks or leaves the
 * field on the screen as it was, as the Cancel of another small form of the dialog does. A dialog without a form has nothing
 * to lose.
 */
async function leavesDialog(user: Opened["user"], where: string, looked: Looked) {
  const box = dialogs().at(-1);
  const field = box && fieldIn(box);
  if (!field) return;
  looked.dialogForms += 1;
  await change(user, field);
  const held = () => `${(field as HTMLInputElement).value} ${(field as HTMLInputElement).checked}`;
  const typed = held();
  // a closed dialog that is gone from the page still answers a query inside of it, so it has to be among the open ones
  const stays = () => dialogs().includes(box) && shown(box, "input, textarea, select").includes(field) && held() === typed;
  await user.keyboard("{Escape}");
  await frames();
  if (!question()) {
    looked.left.push(`${where}: Escape closes over typed input`);
    return;
  }
  await keep(user);
  // by the buttons that were not pressed yet: a Cancel that closes its own small form goes away and moves the ones after it
  const pressed = new Set<HTMLElement>();
  const unpressed = () => shown<HTMLElement>(box, "button").filter((button) => nameOf(button) === t("common.cancel") && !pressed.has(button));
  for (let way = unpressed().length; way > 0; way -= 1) {
    const button = unpressed()[0];
    if (!button) return;
    pressed.add(button);
    await user.click(button);
    await frames();
    if (question()) await keep(user);
    else if (!stays()) {
      looked.left.push(`${where}: Cancel leaves typed input`);
      return;
    }
  }
}

/** A Cancel beside a form of the page asks before the typed input is lost. */
async function leavesPage(one: PageData, device: Device, where: string, path: string[], looked: Looked) {
  if (dialogs().length > 0) return;
  const forms = () => shown<HTMLFormElement>(main(), "form").filter((form) => fieldIn(form));
  const ways = (form: HTMLElement) => [...within(form).queryAllByRole("button", { name: t("common.cancel") }), ...within(form).queryAllByRole("link", { name: t("common.cancel") })];
  const count = forms().filter((form) => ways(form).length > 0).length;
  for (let index = 0; index < count; index += 1) {
    const { user } = await draw(one, { device });
    for (const part of path) await choosePart(user, part);
    const form = forms().filter((candidate) => ways(candidate).length > 0)[index]!;
    looked.pageForms += 1;
    await change(user, fieldIn(form)!);
    await user.click(ways(form)[0]!);
    await frames();
    if (!question()) looked.left.push(`${where}: Cancel of the form of the page does not ask`);
  }
}

/** A form that an action has put on the page itself: its Cancel asks too. */
async function leavesRevealed(user: Opened["user"], where: string, looked: Looked) {
  const ways = (form: HTMLElement) => within(form).queryAllByRole("button", { name: t("common.cancel") });
  const form = shown<HTMLFormElement>(main(), "form").find((candidate) => fieldIn(candidate) && ways(candidate).length > 0);
  if (!form) return;
  looked.pageForms += 1;
  await change(user, fieldIn(form)!);
  await user.click(ways(form)[0]!);
  await frames();
  if (!question()) looked.left.push(`${where}: Cancel of the form that opened on the page does not ask`);
}

/** A milestone that is taken from a record is linked again with one choice of the same dialog. */
const undoneInPlace = (name: string) => name.startsWith(t("milestones.unlinkNamed", "").trim()) && dialogs().length > 0;

async function follow(one: Screen, device: Device, page: PageData, place: Place, trigger: Trigger, looked: Looked) {
  const chain = [...place.chain, trigger];
  const where = `${one.name} (${device}) ${chain.map((step) => `"${step.name}"`).join(" > ")}`;
  const opened = await standAt(place, page, device);
  const before = dialogs();
  const waysBefore = cancels().length;
  const sent = opened.sent.length;
  const inPlace = undoneInPlace(trigger.name);
  for (const part of trigger.path) await choosePart(opened.user, part);
  // a button inside a form edits what is not sent yet, so it needs no question as long as it writes nothing
  const inForm = trigger.menu === null && !!shown(main(), "form button").find((button) => nameOf(button) === trigger.name);
  await press(opened.user, where, trigger);
  const asked = dialogs().some((box) => !before.includes(box)) || cancels().length > waysBefore;
  if (trigger.destroys) {
    looked.destroying.add(one.name);
    if (inPlace) return;
    const written = writes(opened, sent);
    if (written.length > 0) looked.destroyed.push(`${where}: sends ${written.join(", ")}`);
    else if (!asked && !inForm) looked.destroyed.push(`${where}: asks nothing`);
  }
  if (!asked) return;
  // A question (an alert dialog) is what stands before an action: its confirming button sends because the person was asked, so
  // it is not followed as an action of its own. Until it is answered nothing is written.
  if (dialogs().some((box) => !before.includes(box) && box.getAttribute("role") === "alertdialog")) {
    const written = writes(opened, sent);
    if (!trigger.destroys && written.length > 0) looked.destroyed.push(`${where}: sends ${written.join(", ")} before its question is answered`);
    await leavesDialog(opened.user, where, looked);
    return;
  }
  // what destroys something is asked about by its own dialog, whose reason is typed input as well; a dialog that another action
  // opens has actions of its own, which are followed once more
  if (!trigger.destroys && chain.length < 3 && dialogs().length > 0) {
    // the dialog as the action opened it, which its actions start from
    const here: Place = { chain, opened, mark: sight() };
    const inner = await triggers(
      opened.user,
      (words) => looked.destroyed.push(`${where}: ${words}`),
      () => searches(opened.user, where, one.name, looked),
    );
    for (const next of inner) await follow(one, device, page, here, next, looked);
    // last, as it types into the forms of the dialog
    const { user } = await standAt(here, page, device);
    await eachPart(user, () => leavesDialog(user, `${one.name} (${device})`, looked));
    return;
  }
  if (dialogs().length === 0) await leavesRevealed(opened.user, where, looked);
  else await leavesDialog(opened.user, where, looked);
}

const walks = new Map<Device, Promise<Looked>>();

/** Walks through every screen of a device once: every part, every action, the dialogs that they open and their forms. */
function walk(device: Device): Promise<Looked> {
  const known = walks.get(device);
  if (known) return known;
  const walked = (async () => {
    const looked: Looked = { destroyed: [], destroying: new Set(), left: [], dialogForms: 0, pageForms: 0, narrowed: [], searched: new Set() };
    for (const one of await screens()) {
      const page = filled(one);
      const where = `${one.name} (${device})`;
      const paths: string[][] = [];
      await eachPart((await draw(page, { device })).user, (path) => void paths.push(path));
      const found = await triggers(
        (await draw(page, { device })).user,
        (words) => looked.destroyed.push(`${where}: ${words}`),
        async () => {},
      );
      for (const path of paths) {
        const opened = await draw(page, { device });
        for (const part of path) await choosePart(opened.user, part);
        await searches(opened.user, where, one.name, looked);
        await leavesPage(page, device, where, path, looked);
      }
      const root: Place = { chain: [], opened: null, mark: "" };
      for (const trigger of found) await follow(one, device, page, root, trigger, looked);
    }
    return looked;
  })();
  walks.set(device, walked);
  return walked;
}

/** What says where the reader is and not what narrows the list. */
const PLACES = new Set(["project", "cursor", "back", "limit", "ccursor", "cback", "href", "tab", "normalizedTab", "auditAfter", "session", "selected", "show", "since", "from", "milestoneId", "view", "scope"]);

/** The server narrows the list of this page: it has filters, the rows that a milestone shows, or the outcomes of a test case. */
const serverFiltered = (page: PageData) => ["filter", "shown", "outcomes"].some((key) => !!page.props[key]);

/** The parameters that the text filters of the screen put into the address: a sample has no field for a filter that is not set. */
async function textParameters(page: PageData): Promise<string[]> {
  const boxes: { path: string[]; box: number }[] = [];
  await eachPart((await openPage(page)).user, (path) => {
    shown(main(), "search input").forEach((_, box) => boxes.push({ path, box }));
  });
  const names = new Set<string>();
  // each box on a screen of its own: what was searched can take the box, or the part that holds it, away
  for (const { path, box } of boxes) {
    const opened = await openPage(page);
    for (const part of path) expect(await choosePart(opened.user, part), `${page.component}: the tab ${part}`).toBe(true);
    const input = shown<HTMLInputElement>(main(), "search input")[box];
    expect(input, `${page.component}: the search box ${box} of ${path.join(" > ")}`).toBeDefined();
    const sent = opened.sent.length;
    await opened.user.type(input!, `${NOTHING}{Enter}`);
    for (const request of opened.sent.slice(sent)) {
      for (const [name, value] of new URL(request.url, "http://console.test").searchParams) if (value === NOTHING) names.add(name);
    }
  }
  return [...names];
}

/** The same page as the server gives it when the filters let no row through: every list of rows is empty. */
function filteredOut(page: PageData, parameters: string[]): PageData {
  const rowsOf = (value: unknown): boolean => Array.isArray(value) && value.length > 0 && typeof value[0] === "object";
  const props: Row = { ...page.props };
  for (const [key, value] of Object.entries(props)) {
    // the choices of the filters and the tabs of a page are no rows
    if (["app", "choice", "tabs", "views"].includes(key)) continue;
    if (rowsOf(value)) props[key] = [];
    else if (value && typeof value === "object" && rowsOf((value as { items?: unknown }).items)) props[key] = { ...value, items: [], matchingCount: 0, truncated: false, nextCursor: null };
  }
  for (const holder of ["filter", "shown"]) {
    const given = page.props[holder] as Row | undefined;
    if (!given) continue;
    const names = [...parameters, ...Object.keys(given).filter((name) => given[name] === null)].filter((name) => !PLACES.has(name) && !(holder === "shown" && name === "kind"));
    props[holder] = { ...given, ...Object.fromEntries(names.map((name) => [name, NOTHING])) };
  }
  if (parameters.includes("q")) props.q = NOTHING;
  if (page.props.outcomes) props.outcome = ["FAIL"];
  return { ...page, props: { ...props, hasFilters: true, narrowed: true, matchingCount: 0, familyMatching: 0 } };
}

/** Tabs that choose a kind of record inside what the screen measures: the menu item of the same name leads to all records. */
const escaped = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
/** A name, with or without a count after it. */
const named = (name: string) => new RegExp(`^${escaped(name)}(\\s*[\\d,.]+.*)?$`);
const pathOf = (link: Element) => new URL(link.getAttribute("href")!, "http://console.test").pathname;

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

veridgerKind("UNIT");

/** The device of the test project that runs this file. */
const device = import.meta.env.UX_DEVICE as Device;
quickFrames();

test.each([device])(
  "on every screen of a %s a control that destroys something asks first: pressing it opens a question and writes nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8684", async (device: Device) => {
    const looked = await walk(device);
    expect([...looked.destroying]).toEqual(
      expect.arrayContaining(["sessions", "passkeys", "grants", "grants-session", "oauth-connections", "oauth-clients", "oauth-ci", "project-ci", "rules", "rule-set", "ms-issues", "verification", "codes"]),
    );
    expect(looked.destroyed).toEqual([]);
  }),
  LONG,
);

test.each([device])(
  "on every screen of a %s leaving a form with typed input asks first: a dialog closed with Escape or Cancel, and a form of a page that is cancelled",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8686", async (device: Device) => {
    const looked = await walk(device);
    expect(looked.dialogForms).toBeGreaterThan(0);
    expect(looked.pageForms).toBeGreaterThan(0);
    expect(looked.left).toEqual([]);
  }),
  LONG,
);

test.each([device])(
  "on every screen of a %s a filtered list that is empty says so and offers to reset the filters, whether the server or the browser filters it",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8685", async (device: Device) => {
    const wrong: string[] = [];
    const server = new Set<string>();
    for (const one of await screens()) {
      if (!serverFiltered(one.page)) continue;
      const { user } = await openPage(filteredOut(one.page, await textParameters(one.page)), { device });
      await eachPart(user, () => {
        // the filters say that they narrow by offering the way back: a part without it has no filter that is set
        if (resetsIn(main()).length === 0) return;
        server.add(one.name);
        const empties = shown<HTMLElement>(main(), "[data-empty]");
        if (empties.length === 0) wrong.push(`${one.name} (${device}): the narrowed list is empty without an empty state`);
        if (empties.some((empty) => resetsIn(empty).length === 0)) wrong.push(`${one.name} (${device}): the filtered empty list offers no reset`);
      });
    }
    const looked = await walk(device);
    expect([...server]).toEqual(
      expect.arrayContaining(["issues", "tasks", "specs", "adrs", "verifications", "reviews", "deliverables", "history", "tests", "test-run", "grants", "oauth-audit", "oauth-connections", "ms-issues", "ms-specs", "ms-tasks", "ms-cases", "ms-runs", "rules"]),
    );
    expect([...looked.searched]).toEqual(expect.arrayContaining(["codes", "projects", "milestones", "grants", "grants-session", ...Object.keys(LONG_LISTS)]));
    expect([...wrong, ...looked.narrowed]).toEqual([]);
  }),
  LONG,
);

test.each([device])(
  "on no screen of a %s a tab and an item of the menu with the same name are two ways to the same thing, in both languages",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8687", async (device: Device) => {
    const wrong: string[] = [];
    const bare = new Set<string>();
    let compared = 0;
    for (const locale of ["en", "ko"] as const) {
      for (const one of await screens()) {
        // the menu of a desktop stands open and names every place; the other devices lead to the same ones
        await openPage(one.page, { app: { locale } });
        const menu = screen.queryByRole("navigation", { name: t("nav.label") });
        if (!menu) {
          bare.add(one.page.component);
          continue;
        }
        const items = within(menu)
          .getAllByRole("link")
          .map((link) => ({ name: (link.textContent ?? "").replace(/[\d,]+$/, "").trim(), path: pathOf(link) }))
          .filter((item) => item.name !== "");
        const { user } = await openPage(one.page, { device, app: { locale } });
        await eachPart(user, () => {
          // a tab that shows a part of this screen in place leads nowhere; a tab that is a link is a second way when it leads where
          // the menu item of its name leads. The place of the screen above its title leads back up and is no tab.
          for (const tab of shown(main(), "nav a[href], a[role=tab][href]").filter((one) => !one.closest(`nav[aria-label="${t("nav.location")}"]`))) {
            compared += 1;
            const item = items.find((entry) => named(entry.name).test((tab.textContent ?? "").trim()));
            if (item && pathOf(tab) === item.path) wrong.push(`${one.name} (${device}, ${locale}): the tab "${tab.textContent}" leads where the menu item does`);
          }
        });
      }
    }
    // only the pages before the console have no menu
    expect([...bare].sort()).toEqual(["login", "oauth-consent", "oauth-entry", "oauth-ready"]);
    expect(compared).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);

test(
  "on every screen a button or link that shows only a sign has a name for a screen reader",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8688", async () => {
    const wrong: string[] = [];
    let signs = 0;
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
    expect(signs).toBeGreaterThan(0);
    expect(wrong).toEqual([]);
  }),
  LONG,
);
