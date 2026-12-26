// SPDX-License-Identifier: AGPL-3.0-or-later

// The shell of the console, which the SPA navigation keeps across pages: the theme switcher (system -> light -> dark), the
// desktop or mobile shell mode with the sidebar drawer (one JS width breakpoint: min-width 75rem / 1200px), and the compact
// bottom tab bar that hides while the owner types.

import { syncScrollLock, isComposingKey } from "./dom.js";

const THEME_KEY = "veridger.theme";
const desktopSidebar = window.matchMedia("(min-width: 75rem)");

/** Whether the owner chose the mobile shell (or the server picked it for the device). */
export function isMobileShell() {
  return document.documentElement.getAttribute("data-view-mode") === "mobile";
}

/** Whether the page is laid out for a desktop: the desktop shell on a window at least 75rem wide. */
export function isDesktopLayout() {
  return !isMobileShell() && desktopSidebar.matches;
}

/** Calls {@code run} when the page changes between the layout of a desktop and the one of a narrow window, until {@code signal} ends it. */
export function whenLayoutChanges(run, signal) {
  desktopSidebar.addEventListener("change", run, { signal });
}

function storageRefused(err) {
  return err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError");
}

function startThemeSwitcher() {
  const themeBtn = document.getElementById("theme-toggle");
  const prefersDark = window.matchMedia("(prefers-color-scheme: dark)");

  function applyTheme(mode) {
    const resolvedMode = mode === "light" || mode === "dark" ? mode : "system";
    const resolvedTheme = resolvedMode === "dark" || (resolvedMode === "system" && prefersDark.matches)
      ? "dark"
      : "light";
    document.documentElement.setAttribute("data-theme", resolvedTheme);
    if (themeBtn) {
      themeBtn.dataset.mode = resolvedMode;
      const label = themeBtn.dataset[resolvedMode] || resolvedMode;
      const textNode = themeBtn.querySelector("[data-theme-text]");
      if (textNode) { textNode.textContent = label; }
      themeBtn.setAttribute("aria-label", (themeBtn.dataset.prefix || "Theme") + ": " + label);
    }
  }

  let storedTheme = "system";
  try {
    storedTheme = window.localStorage.getItem(THEME_KEY) || "system";
  } catch (err) {
    if (!storageRefused(err)) { console.error("Failed to read theme preference", err); }
    storedTheme = "system";
  }
  applyTheme(storedTheme);

  prefersDark.addEventListener("change", () => {
    const mode = themeBtn ? (themeBtn.dataset.mode || "system") : storedTheme;
    if (mode === "system") { applyTheme("system"); }
  });

  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const current = themeBtn.dataset.mode || "system";
      const next = current === "system" ? "light" : (current === "light" ? "dark" : "system");
      storedTheme = next;
      try {
        if (next === "system") { window.localStorage.removeItem(THEME_KEY); }
        else { window.localStorage.setItem(THEME_KEY, next); }
      } catch (err) {
        if (!storageRefused(err)) { console.error("Failed to save theme preference", err); }
      }
      applyTheme(next);
    });
  }
}

function startDrawer() {
  const sidebar = document.getElementById("sidebar");
  const backdrop = document.getElementById("sidebar-backdrop");
  const openBtn = document.getElementById("sidebar-open");
  const closeBtn = document.getElementById("sidebar-close");
  let drawerBackground = [];
  let drawerTrigger = openBtn;

  function setDrawerExpanded(open) {
    const value = open ? "true" : "false";
    if (openBtn) { openBtn.setAttribute("aria-expanded", value); }
    const bottomMenuBtn = document.getElementById("bottom-nav-menu");
    if (bottomMenuBtn) { bottomMenuBtn.setAttribute("aria-expanded", value); }
  }

  function setDrawer(open, restoreFocus = true, triggerEl = null) {
    if (!sidebar || (open && isDesktopLayout()) || (sidebar.dataset.open === "true") === open) { return; }
    sidebar.dataset.open = open ? "true" : "false";
    if (backdrop) { backdrop.hidden = !open; }
    setDrawerExpanded(open);
    syncScrollLock();

    if (open) {
      drawerTrigger = triggerEl || openBtn;
      sidebar.setAttribute("role", "dialog");
      sidebar.setAttribute("aria-modal", "true");
      sidebar.setAttribute("aria-labelledby", "sidebar-name");
      drawerBackground = Array.from(document.body.children).filter((element) =>
        element !== sidebar && element !== backdrop && element.id !== "ui-toast"
        && !element.inert && element.tagName !== "SCRIPT"
      );
      drawerBackground.forEach((element) => { element.inert = true; });
      (sidebar.querySelector('[aria-current="page"]') || closeBtn)?.focus();
      return;
    }

    sidebar.removeAttribute("role");
    sidebar.removeAttribute("aria-modal");
    sidebar.removeAttribute("aria-labelledby");
    drawerBackground.forEach((element) => { element.inert = false; });
    drawerBackground = [];
    if (restoreFocus) {
      const target = drawerTrigger && document.contains(drawerTrigger) ? drawerTrigger : openBtn;
      target?.focus();
    }
  }

  if (openBtn && sidebar) {
    openBtn.addEventListener("click", () => setDrawer(sidebar.dataset.open !== "true", true, openBtn));
  }
  document.addEventListener("click", (event) => {
    const bottomMenu = event.target instanceof Element ? event.target.closest("#bottom-nav-menu") : null;
    if (!bottomMenu || !sidebar) { return; }
    setDrawer(sidebar.dataset.open !== "true", true, bottomMenu);
  });
  if (closeBtn) {
    closeBtn.addEventListener("click", () => setDrawer(false));
  }
  if (backdrop) {
    backdrop.addEventListener("click", () => setDrawer(false));
  }
  desktopSidebar.addEventListener("change", () => {
    if (isDesktopLayout()) { setDrawer(false, false); }
  });
  document.addEventListener("keydown", (event) => {
    if (isComposingKey(event)) { return; }
    if (!sidebar || sidebar.dataset.open !== "true") { return; }
    if (event.key === "Escape") {
      event.preventDefault();
      setDrawer(false);
    }
  });
  sidebar?.addEventListener("keydown", (event) => {
    if (isComposingKey(event)) { return; }
    if (sidebar.dataset.open !== "true") { return; }
    if (event.key === "Tab") {
      const controls = Array.from(sidebar.querySelectorAll("a[href], button:not([disabled])"))
        .filter((control) => control.checkVisibility({ visibilityProperty: true }));
      if (controls.length === 0) { return; }
      const first = controls[0];
      const last = controls[controls.length - 1];
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    }
  });

  document.addEventListener("veridger:before-page", () => {
    document.body.removeAttribute("data-input-focused");
    setDrawer(false, false);
    document.documentElement.removeAttribute("data-scroll-lock");
  });
}

function isTextControl(el) {
  if (!(el instanceof Element)) { return false; }
  if (el.tagName === "TEXTAREA" || el.tagName === "SELECT" || (el instanceof HTMLElement && el.isContentEditable)) {
    return true;
  }
  if (el.tagName === "INPUT") {
    const type = (el.getAttribute("type") || "text").toLowerCase();
    return !["checkbox", "radio", "button", "submit", "reset", "hidden"].includes(type);
  }
  return false;
}

function startBottomBar() {
  document.addEventListener("focusin", (event) => {
    if (isTextControl(event.target)) {
      document.body.setAttribute("data-input-focused", "");
    }
  });
  document.addEventListener("focusout", (event) => {
    if (!isTextControl(event.relatedTarget)) {
      document.body.removeAttribute("data-input-focused");
    }
  });
}

/** Scrolls the sidebar so that the link of the page shown is in view. */
export function scrollActiveNavIntoView() {
  const activeLink = document.getElementById("sidebar")?.querySelector('a[aria-current="page"]');
  if (activeLink && typeof activeLink.scrollIntoView === "function") {
    activeLink.scrollIntoView({ block: "nearest", behavior: "auto" });
  }
}

/** Starts the shell once for the document; the pages the navigation swaps in keep it. */
export function startShell() {
  startThemeSwitcher();
  startDrawer();
  startBottomBar();
  window.addEventListener("resize", scrollActiveNavIntoView);
}
