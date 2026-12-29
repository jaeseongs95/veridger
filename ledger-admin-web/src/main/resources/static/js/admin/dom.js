// SPDX-License-Identifier: AGPL-3.0-or-later

// The helpers that every feature of the admin pages shares: the polite toast, the scroll lock of the page behind a drawer or a
// dialog, the address check of a link the server sends, the addresses of the application and small form helpers.

const toastTimeouts = { short: 2800, result: 8000 };

/** The toast region of the page (texts of the shared messages are its data attributes), or null on a page without one. */
export function toastRegion() {
  return document.getElementById("ui-toast");
}

/** A shared message of the toast region, or the fallback when the page has none. */
export function message(name, fallback) {
  return toastRegion()?.dataset[name] || fallback;
}

function popoverRefused(err) {
  return err instanceof DOMException && (err.name === "NotSupportedError" || err.name === "InvalidStateError");
}

function promoteToastPopover(region) {
  if (!region || typeof region.showPopover !== "function") { return; }
  try {
    if (region.matches(":popover-open")) { region.hidePopover(); }
    region.showPopover();
  } catch (err) {
    if (!popoverRefused(err)) { console.error("Failed to show toast popover", err); }
  }
}

function hideToastPopoverIfEmpty(region) {
  if (!region || region.children.length > 0 || typeof region.hidePopover !== "function") { return; }
  try {
    if (region.matches(":popover-open")) { region.hidePopover(); }
  } catch (err) {
    if (!popoverRefused(err)) { console.error("Failed to hide toast popover", err); }
  }
}

/**
 * Shows {@code text} in the toast region on top of the page (and of an open dialog) and removes it after a while: a short
 * notice by default, a longer one for the result of a form that was sent ({@code kind} "result"). Answers the toast, or
 * null when there is nothing to show.
 */
export function showToast(text, kind = "short") {
  const region = toastRegion();
  if (!region || !text) { return null; }
  const item = document.createElement("div");
  item.className = "toast";
  item.textContent = text;
  region.appendChild(item);
  promoteToastPopover(region);
  window.setTimeout(() => removeToast(item), toastTimeouts[kind] || toastTimeouts.short);
  return item;
}

/** Removes a toast, and hides the region when no toast is left. */
export function removeToast(item) {
  item.remove();
  hideToastPopoverIfEmpty(toastRegion());
}

function decodeFragment(fragment) {
  try {
    return decodeURIComponent(fragment);
  } catch (err) {
    if (err instanceof URIError) { return fragment; }
    throw err;
  }
}

/** The element that the fragment {@code hash} of an address ("#name", or "") names, or null. */
export function elementOfHash(hash) {
  return hash.length > 1 ? document.getElementById(decodeFragment(hash.slice(1))) : null;
}

/** Whether {@code element} is drawn now: it has a box, its visibility does not hide it and no closed details holds it. */
export function isShown(element) {
  return element.getClientRects().length > 0 && window.getComputedStyle(element).visibility === "visible"
    && !element.closest("details:not([open]) > :not(summary)");
}

/** Locks the scroll of the page while the sidebar drawer or a modal dialog is open. */
export function syncScrollLock() {
  const sidebar = document.getElementById("sidebar");
  const drawerOpen = Boolean(sidebar && sidebar.dataset.open === "true");
  const modalOpen = Boolean(document.querySelector("dialog.modal-dialog[open]"));
  document.documentElement.toggleAttribute("data-scroll-lock", drawerOpen || modalOpen);
}

/** Whether {@code href} (sent by the server) is a path of this origin: no scheme, no other host, no control character. */
export function isSafeInternalHref(href) {
  if (typeof href !== "string" || href.length === 0) { return false; }
  if (/[\u0000-\u001F\u007F\\]/.test(href)) { return false; }
  if (!href.startsWith("/") || href.startsWith("//")) { return false; }
  try {
    const parsed = new URL(href, window.location.origin);
    return parsed.origin === window.location.origin && parsed.pathname.startsWith("/");
  } catch (err) {
    if (err instanceof TypeError) { return false; }
    throw err;
  }
}

/** The address {@code href} leads to from this page, or null when it is none. */
export function addressOf(href) {
  try {
    return new URL(href, window.location.href);
  } catch (err) {
    if (err instanceof TypeError) { return null; }
    throw err;
  }
}

/** The path of {@code address} (sent by the server, with or without the origin) on this origin, or null when it leads elsewhere. */
export function internalPath(address) {
  // an address without a path is the page shown, and a browser reads a backslash as a slash: neither is a path of the server
  const url = typeof address === "string" && address.trim() && !address.includes("\\") ? addressOf(address) : null;
  if (!url) { return null; }
  const path = url.pathname + url.search + url.hash;
  return url.origin === window.location.origin && isSafeInternalHref(path) ? path : null;
}

/**
 * The root address of the application: the page names it in {@code <meta name="veridger-base">} (with the context path of
 * the server); a page without it is served at the root of its origin.
 */
export function appBase() {
  const declared = document.querySelector('meta[name="veridger-base"]')?.content;
  return new URL(declared || "/", window.location.href);
}

/**
 * Which page an address shows: its path, and the record that a page of one record names in its query (specs/detail?id=...). The
 * rest of the query (a filter, a page of rows, a sort) shows the same page in another state.
 */
export function pageOf(url) {
  const id = url.searchParams.get("id");
  return id === null ? url.pathname : `${url.pathname}?id=${encodeURIComponent(id)}`;
}

/** The address of {@code path} (relative, such as "webauthn/register") inside the application. */
export function appUrl(path) {
  return new URL(path, appBase());
}

/** Writes "Showing {0} of {1}" (or the pattern of the element) into {@code el}. */
export function formatCount(el, visible, total) {
  if (!el) { return; }
  const pattern = el.dataset.countPattern || "Showing {0} of {1}";
  el.textContent = pattern.replace("{0}", String(visible)).replace("{1}", String(total));
}

/** Sets the value of the field {@code id} and tells the page it changed; an undefined value leaves it as it is. */
export function setField(id, value) {
  const el = document.getElementById(id);
  if (!el || value === undefined) { return; }
  el.value = value;
  el.dispatchEvent(new Event("change", { bubbles: true }));
}

/** Sets the text of the element {@code id}; an undefined value leaves it as it is. */
export function setText(id, value) {
  const el = document.getElementById(id);
  if (!el || value === undefined) { return; }
  el.textContent = value;
}

/** The error of a request for data that the server refused: what was asked for, and the status of the answer. */
export function refusalOf(response, what) {
  return Object.assign(new Error(`${what}: the server answered ${response.status}`), { status: response.status });
}

/** What the page says of a request that failed with {@code err}: the end of the session (401), or else {@code failed}. */
export function reasonOf(err, failed) {
  return (err?.status === 401 && document.getElementById("navigation-status")?.dataset.sessionExpired) || failed;
}

/**
 * Whether a key press is part of a Korean (or other) IME composition: Enter then confirms a syllable, it sends nothing. Safari
 * ends the composition before it sends the key that confirmed it, so isComposing is false there: only the deprecated key code
 * 229 (or the key "Process") still tells that the key went to the IME.
 */
export function isComposingKey(event) {
  return event.isComposing || event.key === "Process" || event.keyCode === 229;
}

/**
 * The object of a JSON data attribute {@code raw}: an absent one is empty; a text that is no JSON object is an error
 * (logged with {@code what} it held), never an empty object, so that a save cannot replace what was stored with nothing.
 */
export function parseJsonObject(raw, what) {
  if (!raw) { return { ok: true, value: {} }; }
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (err) {
    if (!(err instanceof SyntaxError)) { throw err; }
    console.error(`Failed to parse the JSON of ${what}`, err);
    return { ok: false };
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    console.error(`Expected a JSON object for ${what}`);
    return { ok: false };
  }
  return { ok: true, value: parsed };
}

/** The ISO instant {@code days} days from now, without milliseconds. */
export function isoDaysFromNow(days) {
  return new Date(Date.now() + days * 24 * 60 * 60 * 1000).toISOString().replace(/\.\d{3}Z$/, "Z");
}

/**
 * Makes {@code input} call {@code apply} on each change, but not while a Korean IME composition is open: the syllable
 * being composed is no input yet, and {@code apply} runs once when it ends. An input that is hidden or loses the focus during a
 * composition gets no event of its end: it ends there too. Answers whether a composition is open now.
 */
export function onSettledInput(input, apply, signal) {
  let composing = false;
  const options = signal ? { signal } : undefined;
  input.addEventListener("compositionstart", () => { composing = true; }, options);
  const settle = () => {
    if (!composing) { return; }
    composing = false;
    apply();
  };
  input.addEventListener("compositionend", settle, options);
  input.addEventListener("blur", settle, options);
  input.addEventListener("input", () => { if (!composing) { apply(); } }, options);
  return () => composing;
}
