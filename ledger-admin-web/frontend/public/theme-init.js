// SPDX-License-Identifier: AGPL-3.0-or-later
// Runs before the first paint, so a page never flashes in the wrong theme (src/lib/theme.ts changes it afterwards).
(() => {
  let stored = null;
  try {
    stored = localStorage.getItem("veridger.theme");
  } catch {
    // a browser that blocks the storage follows the system
  }
  const dark = stored === "dark" || (stored !== "light" && matchMedia("(prefers-color-scheme: dark)").matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
})();
