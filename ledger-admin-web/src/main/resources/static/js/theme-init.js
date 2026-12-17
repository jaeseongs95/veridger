"use strict";
(() => {
  const root = document.documentElement;
  let stored = null;
  try {
    stored = window.localStorage.getItem("veridger.theme");
  } catch (err) {
    if (!(err instanceof DOMException && (err.name === "SecurityError" || err.name === "QuotaExceededError"))) {
      console.error("Failed to read stored theme", err);
    }
    stored = null;
  }
  const prefersDark = Boolean(window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches);
  const dark = stored === "dark" || (stored !== "light" && prefersDark);
  root.setAttribute("data-theme", dark ? "dark" : "light");
  const viewMeta = document.querySelector('meta[name="veridger-view-mode"]');
  root.setAttribute("data-view-mode", viewMeta && viewMeta.content === "mobile" ? "mobile" : "desktop");
})();
