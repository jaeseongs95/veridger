// SPDX-License-Identifier: AGPL-3.0-or-later

// The SPA navigation of the console: a link to a page of the console or a form sent to the application loads the next page
// with fetch and swaps its content in place ("veridger:before-page", then "veridger:page"), with the history, the scroll
// position and the focus of a full page load. Anything else (another origin, a file upload, a download) is left to the browser.

import { addressOf, appBase, parseJsonObject, showToast, removeToast } from "./dom.js";

// The code of the server's refusal of a form whose token is gone (AdminCode).
const CSRF_REJECTED = "CSRF_REJECTED";

/** The code of a refusal that the server answered with, as a problem (JSON) or as its error page. */
function refusalCode(response, text) {
  if (/\bjson\b/.test(response.headers.get("content-type") || "")) {
    const problem = parseJsonObject(text, "a refusal of the server");
    return problem.ok ? problem.value.code : undefined;
  }
  return new DOMParser().parseFromString(text, "text/html").querySelector("[data-error-code]")?.dataset.errorCode;
}

/** Starts the navigation once for the document; a page without the navigation status (sign-in, setup) has none. */
export function startNavigation() {
  const status = document.getElementById("navigation-status");
  if (!status || !window.history.pushState) { return; }

  const progress = document.getElementById("nav-progress");
  const navLinks = [...document.querySelectorAll("#sidebar .sidebar-nav a[href]")];
  const base = appBase();
  const detailPaths = ["specs/detail", "tasks/detail", "criteria/detail", "codes", "project-attributes",
    "tests/new"];
  const pages = new Set([...navLinks.map((link) => addressOf(link.href)?.pathname),
    ...detailPaths.map((path) => new URL(path, base).pathname)]);
  const detailPrefixes = ["issues/", "milestones/", "deliverables/", "adrs/", "verifications/",
    "tests/", "tests/runs/"]
    .map((path) => new URL(path, base).pathname);
  let displayed = new URL(window.location.href);
  let nextEntry = 0;
  let currentEntry = nextEntry;
  let pending;
  let progressTimer = 0;
  const scrollPositions = new Map();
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
        && /^[^/]+$/.test(url.pathname.slice(prefix.length))));
  }

  // Numbers the entry that follows the current one in the history. The browser drops the entries that were ahead, so no way
  // leads back to them and their scroll positions are dropped too.
  function followingEntry() {
    for (const entry of scrollPositions.keys()) {
      if (entry > currentEntry) { scrollPositions.delete(entry); }
    }
    return ++nextEntry;
  }

  function clearNavError() {
    document.querySelectorAll("[data-spa-nav-error]").forEach((el) => el.remove());
  }

  function showNavError(url, entry) {
    const alerts = document.querySelector(".global-alerts");
    if (!alerts) { return; }
    clearNavError();
    const banner = document.createElement("div");
    banner.className = "alert alert-danger";
    banner.setAttribute("role", "alert");
    banner.dataset.spaNavError = "";

    const msg = document.createElement("span");
    msg.textContent = status.dataset.loadFailed || "Could not load the page.";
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
    const main = document.getElementById("main");
    if (main) { main.setAttribute("aria-busy", String(busy)); }
    status.textContent = busy ? status.dataset.loading : "";
    if (progressTimer) {
      window.clearTimeout(progressTimer);
      progressTimer = 0;
    }
    if (progress) {
      if (busy) {
        progressTimer = window.setTimeout(() => { progress.hidden = false; }, 300);
      } else {
        progress.hidden = true;
      }
    }
  }

  function replacePage(incoming) {
    document.dispatchEvent(new Event("veridger:before-page"));
    document.title = incoming.title;
    document.documentElement.lang = incoming.documentElement.lang;
    for (const selector of ["#main", ".topbar-location", ".global-alerts", ".topbar .logout",
      "#bottom-nav", ".view-mode-switch", 'meta[name="_csrf"]', 'meta[name="_csrf_header"]']) {
      const previous = document.querySelector(selector);
      const fresh = incoming.querySelector(selector);
      if (previous && fresh) { previous.replaceWith(fresh); }
    }
    const activeHref = incoming.querySelector("#sidebar a[aria-current='page']")?.getAttribute("href");
    navLinks.forEach((link) => {
      if (link.getAttribute("href") === activeHref) { link.setAttribute("aria-current", "page"); }
      else { link.removeAttribute("aria-current"); }
    });
    document.dispatchEvent(new Event("veridger:page"));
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

  function decodeFragment(fragment) {
    try {
      return decodeURIComponent(fragment);
    } catch (err) {
      if (err instanceof URIError) { return fragment; }
      throw err;
    }
  }

  function focusPage(url, position, sent) {
    const main = document.getElementById("main");
    const outcome = sent && formOutcome(main);
    if (outcome) {
      showOutcome(outcome);
      return true;
    }
    if (!main.contains(document.activeElement)) {
      const heading = main.querySelector("h1") || main;
      heading.setAttribute("tabindex", "-1");
      heading.focus({ preventScroll: true });
    }
    const anchor = url.hash && document.getElementById(decodeFragment(url.hash.slice(1)));
    if (position) { window.scrollTo(...position); }
    else if (anchor) { anchor.scrollIntoView(); }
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
  function showLoaded(incoming, destination, { url, body, form, entry, response, preservedScroll }) {
    try {
      if (body && !response.redirected && destination.pathname !== displayed.pathname) {
        destination.href = displayed.href;
      }
      destination.hash = (body && response.redirected && form.dataset.spaAnchor) || url.hash;
      replacePage(incoming);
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
      const restoreScroll = entry !== undefined ? scrollPositions.get(entry)
        : (response.redirected ? preservedScroll : undefined);
      const showedOutcome = focusPage(destination, restoreScroll, Boolean(body));
      if (preservedScroll && response.redirected && !showedOutcome) { announceResult(); }
    } catch (fault) {
      console.error("Failed to show the loaded page", fault);
      loadDocument(destination);
    }
  }

  async function navigate(url, { body, form, entry } = {}) {
    pending?.controller.abort();
    clearNavError();
    const request = { controller: new AbortController(), write: Boolean(body) };
    pending = request;
    const preservedScroll = body && form?.hasAttribute("data-spa-preserve-scroll")
      ? [window.scrollX, window.scrollY]
      : undefined;
    scrollPositions.set(currentEntry, [window.scrollX, window.scrollY]);
    setBusy(true);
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
        form.prepend(warning);
        form.dispatchEvent(new CustomEvent("veridger:write-failed", { bubbles: true }));
      } else {
        showNavError(url, entry);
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
      if (response.status === 401) {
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

      showLoaded(incoming, destination, { url, body, form, entry, response, preservedScroll });
    } catch (failure) {
      // a request that a later one replaced has nothing to tell
      if (pending !== request || request.controller.signal.aborted) { return; }
      console.error("Failed to load the page", failure);
      reportFailure(undefined);
    } finally {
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
    if (!refusedWhileWriting()) { void navigate(url); }
  });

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
      void navigate(action);
    } else {
      void navigate(action, { body: fields, form });
    }
  });

  window.addEventListener("popstate", (event) => {
    if (pending?.write) {
      window.history.pushState({ veridgerEntry: currentEntry }, "", displayed);
      refusedWhileWriting();
      return;
    }
    const url = new URL(window.location.href);
    if (!isPage(url)) { window.location.reload(); return; }
    let entry = event.state?.veridgerEntry;
    if (entry === undefined) {
      entry = followingEntry();
      window.history.replaceState({ veridgerEntry: entry }, "", url);
    }
    if (url.pathname === displayed.pathname && url.search === displayed.search && displayed.hash !== url.hash) {
      scrollPositions.set(currentEntry, [window.scrollX, window.scrollY]);
      currentEntry = entry;
      displayed = url;
      focusPage(url, scrollPositions.get(entry));
      return;
    }
    void navigate(url, { entry });
  });
}
