// SPDX-License-Identifier: AGPL-3.0-or-later

// The tags on the form of a test case ([data-tag-picker]): a search box that narrows the checkboxes by name or code, and the
// number of tags that are chosen and shown. Without the script every tag is shown.

import { onSettledInput } from "./dom.js";

/** Connects the search box and the count of a tag picker. */
export function connectTagPicker(picker, signal) {
  const search = picker.querySelector("[data-tag-search]");
  const count = picker.querySelector("[data-tag-count]");
  const searchBar = picker.querySelector("[data-tag-search-bar]");
  if (!search || !count || !searchBar) { return; }
  const options = [...picker.querySelectorAll("[data-tag-option]")].map((label) => ({
    label,
    box: label.querySelector('input[type="checkbox"]'),
    text: label.textContent.toLowerCase()
  }));

  const refresh = () => {
    const wanted = search.value.trim().toLowerCase();
    options.forEach(({ label, text }) => { label.hidden = !text.includes(wanted); });
    const chosen = options.filter(({ box }) => box.checked).length;
    const shown = options.filter(({ label }) => !label.hidden).length;
    count.textContent = count.dataset.countPattern.replace("{0}", String(chosen)).replace("{1}", String(shown))
      .replace("{2}", String(options.length));
  };

  onSettledInput(search, refresh, signal);
  // a search changes nothing of the case: the dialog around it must not ask about unsaved edits, and Enter must not save
  for (const name of ["input", "change"]) {
    search.addEventListener(name, (event) => { event.stopPropagation(); }, { signal });
  }
  search.addEventListener("keydown", (event) => {
    if (event.key === "Enter") { event.preventDefault(); }
  }, { signal });
  picker.addEventListener("change", refresh, { signal });
  // the fields have their first values again only after the event
  picker.closest("form")?.addEventListener("reset", () => { queueMicrotask(refresh); }, { signal });

  searchBar.hidden = false;
  count.hidden = false;
  refresh();
}
