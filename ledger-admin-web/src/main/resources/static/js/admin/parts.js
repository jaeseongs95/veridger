// SPDX-License-Identifier: AGPL-3.0-or-later

// The parts of the page: the elements directly inside #main, and those inside an element that is divided further (data-parts).
// Each part is remembered as the server sent it, before the scripts change it. When the same page comes again (a filter, the next
// rows, a saved change), only the parts that the server now sends differently are replaced: the others stay in place with what
// is typed, chosen, open and scrolled in them.

/**
 * @typedef {Object} Part
 * @property {Element} element
 * @property {string|null} source the element as the server sent it, or null once a script has shown other data in it
 * @property {Part[]|null} parts the parts inside an element that is divided further
 */

const DIVIDED = "data-parts";
// What the server makes anew for each answer: it says nothing about a change, and what the page has still counts.
const OF_ONE_ANSWER = 'input[name="_csrf"], input[name="operationKey"]';
// The parts of the frame around #main that belong to a page. The messages of an answer are always those of the answer.
const FRAME = [".topbar-location", ".topbar .logout", "#bottom-nav", ".view-mode-switch",
  'meta[name="_csrf"]', 'meta[name="_csrf_header"]'];
const MESSAGES = ".global-alerts";

let shown = { main: "", parts: [], frame: new Map() };
let kept = new Set();

function sourceOf(element, whole) {
  const copy = element.cloneNode(whole);
  copy.querySelectorAll(OF_ONE_ANSWER).forEach((input) => input.removeAttribute("value"));
  return copy.outerHTML;
}

/** @returns {Part[]} */
function partsIn(element) {
  return [...element.children].map((child) => {
    const divided = child.hasAttribute(DIVIDED);
    return { element: child, source: sourceOf(child, !divided), parts: divided ? partsIn(child) : null };
  });
}

function read(source) {
  const main = source.getElementById("main");
  return {
    main: main ? sourceOf(main, false) : "",
    parts: main ? partsIn(main) : [],
    frame: new Map(FRAME.map((selector) => [selector, source.querySelector(selector)])
      .filter(([, element]) => element).map(([selector, element]) => [selector, sourceOf(element, true)]))
  };
}

/** Remembers the page that the browser loaded; called before any feature changes it. */
export function rememberPage() {
  shown = read(document);
  kept = new Set();
}

function* leavesOf(parts) {
  for (const part of parts) {
    if (part.parts) { yield* leavesOf(part.parts); }
    else { yield part; }
  }
}

/** Says that a script has put other data into the part that holds {@code element}: the next page brings that part anew. */
export function partChanged(element) {
  for (const part of leavesOf(shown.parts)) {
    if (part.element.contains(element)) { part.source = null; }
  }
}

/** Whether {@code element} was on the page before the last change of its parts, and has its features and its state already. */
export function wasKept(element) {
  for (let at = element; at; at = at.parentElement) {
    if (kept.has(at)) { return true; }
  }
  return false;
}

// Whether the part stays: the server sends it as before, it is still there, and nothing in it is over with this answer (the form
// that was sent, an open dialog).
function stays(before, after, form) {
  if (before.source === null || before.source !== after.source) { return false; }
  if (before.parts) { return true; }
  const { element } = before;
  return element.isConnected && !(form && element.contains(form))
    && !element.matches("dialog[open]") && !element.querySelector("dialog[open]");
}

// The longest run of parts, in their order, that stay: a map from the new part to the one on the page.
function pairs(before, after, form) {
  const same = before.map((old) => after.map((fresh) => stays(old, fresh, form)));
  const length = Array.from({ length: before.length + 1 }, () => new Array(after.length + 1).fill(0));
  for (let i = before.length - 1; i >= 0; i--) {
    for (let k = after.length - 1; k >= 0; k--) {
      length[i][k] = same[i][k] ? length[i + 1][k + 1] + 1 : Math.max(length[i + 1][k], length[i][k + 1]);
    }
  }
  const found = new Map();
  for (let i = 0, k = 0; i < before.length && k < after.length;) {
    if (same[i][k]) { found.set(after[k++], before[i++]); }
    else if (length[i + 1][k] >= length[i][k + 1]) { i++; }
    else { k++; }
  }
  return found;
}

function change(parent, before, after, form, added) {
  const staying = pairs(before, after, form);
  const still = new Set(staying.values());
  before.filter((part) => !still.has(part)).forEach((part) => part.element.remove());
  let previous = null;
  return after.map((fresh) => {
    const old = staying.get(fresh);
    if (!old) {
      // after the part before it: what a script put in front of the next part stays with that part
      if (previous) { previous.after(fresh.element); }
      else { parent.prepend(fresh.element); }
      added.push(fresh.element);
      previous = fresh.element;
      return fresh;
    }
    previous = old.element;
    if (old.parts) {
      return { ...old, parts: change(old.element, old.parts, fresh.parts, form, added) };
    }
    kept.add(old.element);
    return old;
  });
}

function changeFrame(incoming, next) {
  for (const selector of FRAME) {
    const previous = document.querySelector(selector);
    const fresh = incoming.querySelector(selector);
    if (previous && fresh && shown.frame.get(selector) !== next.frame.get(selector)) { previous.replaceWith(fresh); }
  }
  const messages = incoming.querySelector(MESSAGES);
  if (messages) { document.querySelector(MESSAGES)?.replaceWith(messages); }
}

/**
 * Shows the page {@code incoming}. With {@code samePage}, only what differs from the page shown is replaced, and the part of the
 * {@code form} that was sent. Answers the elements that are new, in their order, or null when all of the page is.
 */
export function showPage(incoming, { samePage = false, form } = {}) {
  const next = read(incoming);
  const main = document.getElementById("main");
  const added = [];
  const partly = samePage && next.main === shown.main;
  kept = new Set();
  changeFrame(incoming, next);
  if (partly) {
    next.parts = change(main, shown.parts, next.parts, form, added);
    // a form that stays is sent with the token of this answer
    const token = document.querySelector('meta[name="_csrf"]')?.content;
    if (token) { main.querySelectorAll('input[name="_csrf"]').forEach((input) => { input.value = token; }); }
  } else {
    main.replaceWith(incoming.getElementById("main"));
  }
  shown = next;
  return partly ? added : null;
}
