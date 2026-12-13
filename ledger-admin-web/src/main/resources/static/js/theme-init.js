"use strict";
(() => {
  const root = document.documentElement;
  let stored = null;
  try {
    stored = window.localStorage.getItem("veridger.theme");
  } catch (ignored) {
    stored = null;
  }
  const prefersDark = Boolean(window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches);
  const dark = stored === "dark" || (stored !== "light" && prefersDark);
  root.setAttribute("data-theme", dark ? "dark" : "light");
})();
