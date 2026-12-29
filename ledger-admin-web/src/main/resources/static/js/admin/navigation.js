// SPDX-License-Identifier: AGPL-3.0-or-later

// The SPA navigation of the console: a link to a page of the console or a form sent to the application loads the next page
// with fetch and shows it in place ("veridger:before-page", then "veridger:page"), with the history, the scroll position and
// the focus of a full page load. When the same page comes again (a filter, the next rows, a saved change), only the parts of it
// that changed are replaced (parts.js). Anything else (another origin, a file upload, a download) is left to the browser.

import { addressOf, appBase, elementOfHash, pageOf, parseJsonObject, showToast, removeToast } from "./dom.js";
import { showPage } from "./parts.js";
import { startWaiting } from "./progress.js";
import { returnTo, spotOf } from "./spot.js";

// The code of the server's refusal of a form whose token is gone (AdminCode).
const CSRF_REJECTED = "CSRF_REJECTED";
// How many entries behind the current one keep their scroll position: within the 50 entries that Chromium and Firefox keep in the
// history of a tab, which also hold the empty page that the tab opened with and the page that the visit began on, since the
// position of an entry that the browser has dropped is never used again.
export const KEPT_POSITIONS = 47;

/** The code of a refusal that the server answered with, as a problem (JSON) or as its error page. */
function refusalCode(response, text) {
  if (/\bjson\b/.test(response.headers.get("content-type") || "")) {
    const problem = parseJsonObject(text, "a refusal of the server");
    return problem.ok ? problem.value.code : undefined;
  }
  return new DOMParser().parseFromString(text, "text/html").querySelector("[data-error-code]")?.dataset.errorCode;
}

// Shows a page of the console in place; the browser loads it where the navigation is not started or does not know the page.
let show = (url) => {
  window.location.assign(url);
  return true;
};

/**
 * Goes to {@code url}, as if {@code origin} (the control that was used) were a link to it. Answers whether it does: not while a form
 * is being sent.
 */
export function visit(url, origin) {
  return show(url, origin);
}

/** Starts the navigation once for the document; a page without the navigation status (sign-in, setup) has none. */
export function startNavigation() {
  const status = document.getElementById("navigation-status");
  if (!status || !window.history.pushState) { return; }

  const navLinks = [...document.querySelectorAll("#sidebar .sidebar-nav a[href]")];
  const base = appBase();
  const signInPath = new URL("login", base).pathname;
  // the pages of the console that no link of the sidebar names: each GET page of the controllers is one of these, a link of
  // the sidebar, a page below one of the prefixes or one of the patterns
  const detailPaths = ["specs/detail", "tasks/detail", "codes", "project-attributes",
    "tests/new", "coverage", "purposes", "reviews/guidelines"];
  const pages = new Set([...navLinks.map((link) => addressOf(link.href)?.pathname),
    ...detailPaths.map((path) => new URL(path, base).pathname)]);
  const detailPrefixes = ["issues/", "milestones/", "deliverables/", "adrs/", "verifications/",
    "tests/", "tests/runs/", "rule-sets/"]
    .map((path) => new URL(path, base).pathname);
  const basePath = base.pathname;
  const detailPatterns = [/^projects\/[^/]+\/(?:rules|ci)$/];
  let displayed = new URL(window.location.href);
  let nextEntry = 0;
  let currentEntry = nextEntry;
  let pending;
  const scrollPositions = new Map();
  // the numbers of the entries that have a way back or forth, in the order of the history
  const trail = [currentEntry];
  const resultToasts = new Set();
  const waitToasts = new Set();

  window.history.replaceState({ veridgerEntry: currentEntry }, "", displayed);
  window.history.scrollRestoration = "manual";

  document.addEventListener("veridger:url-replaced", () => {
    displayed = new URL(window.location.href);
  });

  function isPage(url) {
    return url.origin === base.origin && (pages.has(url.pathname)
      || detailPrefixes.some((prefix) => url.pathname.startsWith(prefix)
        && /^[^/]+$/.test(url.pathname.slice(prefix.length)))
      || (url.pathname.startsWith(basePath)
        && detailPatterns.some((pattern) => pattern.test(url.pathname.slice(basePath.length)))));
  }

  // Numbers the entry that follows the current one in the history. The browser drops the entries that were ahead, so no way
  // leads back to them and their scroll positions are dropped too; of the entries behind, only the nearest KEPT_POSITIONS keep
  // theirs, so a long visit holds no growing list (an older entry shows its page from the top). How near an entry is follows
  // from the order of the history, not from its number: after a step back the next entry gets a number far above its neighbour.
  function followingEntry() {
    const at = trail.indexOf(currentEntry);
    // an entry older than the trail reaches has all of the trail ahead of it
    const ahead = at < 0 ? trail.splice(0, trail.length, currentEntry) : trail.splice(at + 1);
    ahead.forEach((entry) => scrollPositions.delete(entry));
    trail.push(++nextEntry);
    while (trail.length > KEPT_POSITIONS + 1) { scrollPositions.delete(trail.shift()); }
    return nextEntry;
  }

  // Whether the server sent the request to the sign-in page: that is what a browser gets instead of a 401 when nobody is
  // signed in any more. A sign-out that the owner asked for leads there too, and says so in its address.
  function signInLost(response, destination) {
    return response.redirected && destination.origin === base.origin && destination.pathname === signInPath
      && !destination.searchParams.has("logout");
  }

  function clearNavError() {
    document.querySelectorAll("[data-spa-nav-error]").forEach((el) => el.remove());
  }

  function showNavError(url, entry, reason) {
    const alerts = document.querySelector(".global-alerts");
    if (!alerts) { return; }
    clearNavError();
    const banner = document.createElement("div");
    banner.className = "alert alert-danger";
    banner.setAttribute("role", "alert");
    banner.dataset.spaNavError = "";

    const msg = document.createElement("span");
    msg.textContent = reason || status.dataset.loadFailed || "Could not load the page.";
    banner.appendChild(msg);

    const actions = document.createElement("div");
    actions.dataset.spaNavErrorActions = "";

    const retryBtn = document.createElement("button");
    retryBtn.type = "button";
    retryBtn.className = "secondary btn-sm";
    retryBtn.textContent = status.dataset.retry || "Retry";
    retryBtn.addEventListener("click", () => {
      if (refusedWhileWriting()) { return; }
      clearNavError();
      void navigate(url, { entry });
    });
    actions.appendChild(retryBtn);

    const reloadLink = document.createElement("a");
    reloadLink.className = "button secondary btn-sm";
    reloadLink.href = url.href;
    reloadLink.dataset.spaBypass = "true";
    reloadLink.textContent = status.dataset.reload || "Full reload";
    actions.appendChild(reloadLink);

    banner.appendChild(actions);
    alerts.prepend(banner);
    retryBtn.focus();
  }

  function setBusy(busy) {
    document.getElementById("main")?.setAttribute("aria-busy", String(busy));
  }

  // Answers what is new on the page, or null when all of it is.
  function replacePage(incoming, change) {
    document.dispatchEvent(new Event("veridger:before-page"));
    document.title = incoming.title;
    document.documentElement.lang = incoming.documentElement.lang;
    const added = showPage(incoming, change);
    const activeHref = incoming.querySelector("#sidebar a[aria-current='page']")?.getAttribute("href");
    navLinks.forEach((link) => {
      if (link.getAttribute("href") === activeHref) { link.setAttribute("aria-current", "page"); }
      else { link.removeAttribute("aria-current"); }
    });
    document.dispatchEvent(new Event("veridger:page"));
    return added;
  }

  // Whether the node "first" comes before the node "second" in the document: "second" is inside "first" or starts after it.
  function precedes(first, second) {
    if (first.contains(second)) { return first !== second; }
    const range = document.createRange();
    range.selectNode(first);
    return range.comparePoint(second, 0) > 0;
  }

  // What a form came back with after it was sent, where the page shows it: the first input the server marked as wrong (with
  // the result that describes it), or else the result of the form (data-form-result). None while a dialog shows the form
  // again; what a dialog holds is the dialog's to show.
  function formOutcome(main) {
    if (main.querySelector("dialog[open]")) { return undefined; }
    const onPage = (selector) => [...main.querySelectorAll(selector)].find((element) => !element.closest("dialog"));
    const field = onPage('[aria-invalid="true"]');
    if (field) {
      const described = (field.getAttribute("aria-describedby") || "").split(/\s+/)
        .map((id) => id && document.getElementById(id))
        .find((element) => element && element.hasAttribute("data-form-result"));
      const shown = described ? [described, field] : [field];
      shown.sort((a, b) => (precedes(a, b) ? -1 : 1));
      return { focus: field, shown };
    }
    const result = onPage("[data-form-result]");
    return result ? { focus: result, shown: [result] } : undefined;
  }

  // Brings what the form came back with into view from the top of the page, or from its first part, below the sticky bar,
  // when it does not fit there. The keyboard focus goes to the input to correct or to the result.
  function showOutcome(outcome) {
    window.scrollTo(0, 0);
    const [first] = outcome.shown;
    const last = outcome.shown[outcome.shown.length - 1];
    if (last.getBoundingClientRect().bottom > window.innerHeight) { first.scrollIntoView({ block: "start" }); }
    if (last.getBoundingClientRect().bottom > window.innerHeight) { last.scrollIntoView({ block: "end" }); }
    if (!outcome.focus.matches("input, select, textarea, button")) { outcome.focus.setAttribute("tabindex", "-1"); }
    outcome.focus.focus({ preventScroll: true });
  }

  // After a part of the page was replaced on a request from inside it (a filter, the next rows, a sorted list), the owner stays
  // where they were: the control they used keeps the focus, and the window its position, unless that has left the first new part
  // above it; then the part is shown from its start and takes the focus.
  function stayInPlace(spot, position, added) {
    window.scrollTo(...position);
    const first = added.find((element) => !element.matches("dialog") && element.getClientRects().length > 0);
    if (first && first.getBoundingClientRect().top < 0) {
      first.scrollIntoView({ block: "start" });
      if (!first.hasAttribute("tabindex")) { first.setAttribute("tabindex", "-1"); }
      first.focus({ preventScroll: true });
    } else if (!returnTo(spot)) {
      focusHeading();
    }
  }

  function focusHeading() {
    const main = document.getElementById("main");
    if (main.contains(document.activeElement)) { return; }
    const heading = main.querySelector("h1") || main;
    heading.setAttribute("tabindex", "-1");
    heading.focus({ preventScroll: true });
  }

  function focusPage(url, position, sent, spot) {
    const main = document.getElementById("main");
    const outcome = sent && formOutcome(main);
    if (outcome) {
      showOutcome(outcome);
      return true;
    }
    if (!returnTo(spot)) { focusHeading(); }
    const anchor = elementOfHash(url.hash);
    if (position) { window.scrollTo(...position); }
    // a fragment in a closed dialog (the card of a record) has no place on the page to scroll to
    else if (anchor?.getClientRects().length) { anchor.scrollIntoView(); }
    else if (!main.querySelector("dialog[open]")) { window.scrollTo(0, 0); }
    return false;
  }

  // The result of a form that kept the scroll position is also told in a toast, which the next page removes.
  function announceResult() {
    const results = [...document.querySelectorAll(".global-alerts .alert-success[role='status']")];
    if (results.length === 0) { return; }
    const toast = showToast(results.map((result) => result.textContent.trim()).join(" "), "result");
    if (toast) { resultToasts.add(toast); }
  }
  document.addEventListener("veridger:before-page", () => {
    resultToasts.forEach(removeToast);
    resultToasts.clear();
  });

  // The notices that a form is still being sent are over with that form.
  function dropWaitToasts() {
    waitToasts.forEach(removeToast);
    waitToasts.clear();
  }

  // Whether a form that changes something is still being sent. A link, a form, the retry or the back button used meanwhile
  // is refused, since it would abort that request: the page says so instead of doing nothing, and a refused form learns that
  // it was not sent.
  function refusedWhileWriting(form) {
    if (!pending?.write) { return false; }
    const toast = showToast(status.dataset.writePending || "A form is being sent. Try again once it is done.");
    if (toast) { waitToasts.add(toast); }
    form?.dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
    return true;
  }

  // Loads destination from the server. An address that differs from the shown one by its fragment only would just scroll
  // the page as it is, so that page is reloaded.
  function loadDocument(destination) {
    const shown = new URL(window.location.href);
    if (destination.hash && destination.pathname === shown.pathname && destination.search === shown.search) {
      window.history.replaceState(window.history.state, "", destination);
      window.location.reload();
    } else {
      window.location.assign(destination);
    }
  }

  // Shows the page a request came back with. The request itself succeeded (its change is saved): a failure here is a fault of
  // the page, logged, and the result page is then loaded by the browser instead of being reported as a failed write.
  function showLoaded(incoming, destination, { url, body, form, entry, response, position, spot }) {
    try {
      if (body && !response.redirected && pageOf(destination) !== pageOf(displayed)) {
        destination.href = displayed.href;
      }
      destination.hash = (body && response.redirected && form.dataset.spaAnchor) || url.hash;
      // the page of another record is another page, though its path is the same: nothing of it is kept
      const samePage = pageOf(destination) === pageOf(displayed);
      const now = spotOf(document.activeElement) ?? spot;
      const added = replacePage(incoming, { samePage, form });
      if (entry === undefined && destination.href !== displayed.href) {
        currentEntry = followingEntry();
        window.history.pushState({ veridgerEntry: currentEntry }, "", destination);
      } else if (entry !== undefined) {
        currentEntry = entry;
        if (destination.href !== window.location.href) {
          window.history.replaceState({ veridgerEntry: entry }, "", destination);
        }
      }
      displayed = destination;
      // what depends on the address of the page shown (the chosen tab) reads it now
      document.dispatchEvent(new Event("veridger:address"));
      if (added && !body && now && entry === undefined && !destination.hash) {
        stayInPlace(now, position, added);
        return;
      }
      const stays = body && response.redirected && form.hasAttribute("data-spa-preserve-scroll");
      const restoreScroll = entry !== undefined ? scrollPositions.get(entry) : (stays ? position : undefined);
      const showedOutcome = focusPage(destination, restoreScroll, Boolean(body),
        added && (stays || entry !== undefined) ? now : null);
      if (stays && !showedOutcome) { announceResult(); }
    } catch (fault) {
      console.error("Failed to show the loaded page", fault);
      loadDocument(destination);
    }
  }

  async function navigate(url, { body, form, entry, origin } = {}) {
    pending?.controller.abort();
    clearNavError();
    const request = { controller: new AbortController(), write: Boolean(body) };
    pending = request;
    const position = [window.scrollX, window.scrollY];
    // a button that is locked while its form is sent loses the focus: where it was is read before that
    const spot = spotOf(document.activeElement) ?? spotOf(origin);
    scrollPositions.set(currentEntry, position);
    setBusy(true);
    const done = startWaiting();
    // a change that failed is told on its form (with the reason when the server gave one); a page that failed to load is told
    // in the navigation status
    const reportFailure = (reason) => {
      if (body) {
        const warning = document.createElement("p");
        warning.className = "alert alert-danger";
        warning.setAttribute("role", "alert");
        warning.textContent = reason || status.dataset.writeFailed;
        form.querySelector("[data-spa-write-error]")?.remove();
        warning.dataset.spaWriteError = "";
        warning.tabIndex = -1;
        form.prepend(warning);
        form.dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
        // the owner is taken to what went wrong, once its tab is shown: a screen reader hears it, and a long form shows it
        warning.focus({ preventScroll: true });
        warning.scrollIntoView({ block: "nearest" });
      } else {
        showNavError(url, entry, reason);
      }
    };
    try {
      const response = await fetch(url, {
        method: body ? "POST" : "GET",
        body,
        signal: request.controller.signal,
        cache: "no-store",
        headers: { Accept: "text/html", "X-Veridger-Spa": "1" }
      });
      const destination = new URL(response.url || url.href);
      const text = await response.text();
      if (pending !== request) { return; }
      if (response.status === 401 || signInLost(response, destination)) {
        reportFailure(status.dataset.sessionExpired);
        return;
      }
      if (response.status === 403 && refusalCode(response, text) === CSRF_REJECTED) {
        reportFailure(status.dataset.csrfExpired);
        return;
      }
      const incoming = new DOMParser().parseFromString(text, "text/html");
      if (destination.origin !== base.origin
          || !incoming.getElementById("navigation-status") || !incoming.getElementById("main")) {
        if (body && !response.redirected) {
          reportFailure(undefined);
          return;
        }
        if (entry === undefined) { window.location.assign(destination); }
        else { window.location.replace(destination); }
        return;
      }
      // A write that failed is told on its form, which stays with what is typed: the error page would replace both. A form that
      // the server shows again after a refusal is not the error page, and is shown as any page.
      const errorPage = incoming.querySelector("#main[data-error-page]");
      if (body && (response.status >= 500 || errorPage)) {
        const notice = errorPage?.querySelector('[role="alert"]');
        const said = notice ? String(notice.textContent).trim() : undefined;
        // after a failure of the server, whether the change was saved is not known
        reportFailure(response.status >= 500 ? [said, status.dataset.writeFailed].filter(Boolean).join(" ") : said);
        return;
      }

      showLoaded(incoming, destination, { url, body, form, entry, response, position, spot });
    } catch (failure) {
      // a request that a later one replaced has nothing to tell
      if (pending !== request || request.controller.signal.aborted) { return; }
      console.error("Failed to load the page", failure);
      reportFailure(undefined);
    } finally {
      done();
      if (pending === request) {
        pending = undefined;
        setBusy(false);
        dropWaitToasts();
      }
    }
  }

  document.addEventListener("click", (event) => {
    if (event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) {
      return;
    }
    const link = event.target.closest("a[href]");
    if (!link || link.dataset.spaBypass === "true" || (link.target && link.target !== "_self") || link.hasAttribute("download")) {
      return;
    }
    const url = addressOf(link.href);
    if (!url || !isPage(url) || (url.hash && url.pathname === displayed.pathname && url.search === displayed.search)) { return; }
    event.preventDefault();
    if (!refusedWhileWriting()) { void navigate(url, { origin: link }); }
  });

  show = (url, origin) => {
    if (refusedWhileWriting()) { return false; }
    if (isPage(url)) { void navigate(url, { origin }); }
    else { window.location.assign(url); }
    return true;
  };

  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (event.defaultPrevented || !form.closest("#main")) { return; }
    const button = event.submitter;
    const method = (button?.getAttribute("formmethod") || form.getAttribute("method") || "get").toLowerCase();
    const action = addressOf(button?.getAttribute("formaction") || form.getAttribute("action") || window.location.href);
    const target = button?.getAttribute("formtarget") || form.getAttribute("target") || "";
    const encoding = (button?.getAttribute("formenctype") || form.getAttribute("enctype") || "application/x-www-form-urlencoded").toLowerCase();
    if (!action || (target && target !== "_self") || action.origin !== base.origin
        || !["get", "post"].includes(method) || encoding !== "application/x-www-form-urlencoded"
        || form.querySelector('input[type="file"]') || (method === "get" && !isPage(action))) { return; }
    event.preventDefault();
    if (refusedWhileWriting(form)) { return; }
    const fields = new URLSearchParams();
    // a form with a file input was left to the browser above, so every value is text
    new FormData(form, button).forEach((value, name) => { fields.append(name, String(value)); });
    if (method === "get") {
      action.search = fields.toString();
      void navigate(action, { form, origin: button });
    } else {
      void navigate(action, { body: fields, form, origin: button });
    }
  });

  window.addEventListener("popstate", (event) => {
    if (pending?.write) {
      window.history.pushState({ veridgerEntry: currentEntry }, "", displayed);
      refusedWhileWriting();
      return;
    }
    const url = new URL(window.location.href);
    // another fragment of the page shown loads nothing, also on a page that the navigation does not load itself
    const fragmentOnly = url.pathname === displayed.pathname && url.search === displayed.search && displayed.hash !== url.hash;
    if (!fragmentOnly && !isPage(url)) { window.location.reload(); return; }
    let entry = event.state?.veridgerEntry;
    if (entry === undefined) {
      entry = followingEntry();
      window.history.replaceState({ veridgerEntry: entry }, "", url);
    }
    if (fragmentOnly) {
      scrollPositions.set(currentEntry, [window.scrollX, window.scrollY]);
      currentEntry = entry;
      displayed = url;
      focusPage(url, scrollPositions.get(entry));
      return;
    }
    void navigate(url, { entry });
  });
}
