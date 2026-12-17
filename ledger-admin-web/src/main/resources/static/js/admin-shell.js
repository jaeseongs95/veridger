"use strict";
(() => {
  // 1. Theme switcher (system -> light -> dark) synced with single dark token block
  const THEME_KEY = "veridger.theme";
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
    if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
      console.error("Failed to read theme preference", err);
    }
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
        if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
          console.error("Failed to save theme preference", err);
        }
      }
      applyTheme(next);
    });
  }

  // 2. Desktop/mobile shell mode & sidebar drawer (single JS width breakpoint: min-width 75rem / 1200px)
  const sidebar = document.getElementById("sidebar");
  const backdrop = document.getElementById("sidebar-backdrop");
  const openBtn = document.getElementById("sidebar-open");
  const closeBtn = document.getElementById("sidebar-close");
  const desktopSidebar = window.matchMedia("(min-width: 75rem)");
  const isMobileShell = () => document.documentElement.getAttribute("data-view-mode") === "mobile";
  const isDesktopLayout = () => !isMobileShell() && desktopSidebar.matches;
  window.VeridgerShell = {
    isMobileShell,
    isDesktopLayout
  };
  let drawerBackground = [];
  let drawerTrigger = openBtn;

  function setDrawerExpanded(open) {
    const value = open ? "true" : "false";
    if (openBtn) { openBtn.setAttribute("aria-expanded", value); }
    const bottomMenuBtn = document.getElementById("bottom-nav-menu");
    if (bottomMenuBtn) { bottomMenuBtn.setAttribute("aria-expanded", value); }
  }

  function syncScrollLock() {
    const drawerOpen = Boolean(sidebar && sidebar.dataset.open === "true");
    const modalOpen = Boolean(document.querySelector("dialog.modal-dialog[open]"));
    document.documentElement.classList.toggle("has-scroll-lock", drawerOpen || modalOpen);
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
    if (event.isComposing || event.keyCode === 229) { return; }
    if (!sidebar || sidebar.dataset.open !== "true") { return; }
    if (event.key === "Escape") {
      event.preventDefault();
      setDrawer(false);
    }
  });
  sidebar?.addEventListener("keydown", (event) => {
    if (event.isComposing || event.keyCode === 229) { return; }
    if (sidebar.dataset.open !== "true") { return; }
    if (event.key === "Tab") {
      const controls = sidebar.querySelectorAll("a[href], button:not([disabled])");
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

  // 3. Hide compact bottom tab bar while typing in an input/select/textarea
  function isTextControl(el) {
    if (!(el instanceof Element)) { return false; }
    if (el.tagName === "TEXTAREA" || el.tagName === "SELECT" || el.getAttribute("contenteditable") === "true") {
      return true;
    }
    if (el.tagName === "INPUT") {
      const type = (el.getAttribute("type") || "text").toLowerCase();
      return !["checkbox", "radio", "button", "submit", "reset", "hidden"].includes(type);
    }
    return false;
  }

  document.addEventListener("focusin", (event) => {
    if (isTextControl(event.target)) {
      document.body.classList.add("is-input-focused");
    }
  });
  document.addEventListener("focusout", (event) => {
    if (!isTextControl(event.relatedTarget)) {
      document.body.classList.remove("is-input-focused");
    }
  });

  function scrollActiveNavIntoView() {
    if (!sidebar) { return; }
    const activeLink = sidebar.querySelector('a[aria-current="page"]');
    if (activeLink && typeof activeLink.scrollIntoView === "function") {
      activeLink.scrollIntoView({ block: "nearest", behavior: "auto" });
    }
  }

  scrollActiveNavIntoView();
  window.addEventListener("resize", scrollActiveNavIntoView);

  document.addEventListener("veridger:before-page", () => {
    document.body.classList.remove("is-input-focused");
    setDrawer(false, false);
    document.documentElement.classList.remove("has-scroll-lock");
  });
  document.addEventListener("veridger:page", scrollActiveNavIntoView);
})();
