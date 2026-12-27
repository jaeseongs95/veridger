// SPDX-License-Identifier: AGPL-3.0-or-later

// Where the owner was on the page, and the way back there after a part of the page was replaced: to the same control, or to the
// one of the new part that stands for it.

import { isFocusableElement, triggerOf } from "./modal.js";

const labelOf = (element) => element.getAttribute("aria-label")
  || (element.matches("a, button, summary") ? element.textContent.trim() : "");

// The caret of a text field; the browser tells none for the other inputs.
const caretOf = (element) => (element.matches("input, textarea") && element.selectionStart !== null
  ? [element.selectionStart, element.selectionEnd] : null);

/** What tells {@code element} (or the button that opened the dialog it is in) apart, or null when it is not in the page. */
export function spotOf(element) {
  const dialog = element?.closest?.("dialog");
  const at = dialog ? triggerOf(dialog) : element;
  if (!at?.closest?.("#main") || at.id === "main") { return null; }
  return {
    element: at, id: at.id, tag: at.tagName, type: at.type, name: at.name, label: labelOf(at), caret: caretOf(at),
    bar: at.closest("[data-filter-compact-bar]")?.dataset.filterCompactBar
  };
}

function standIn(spot) {
  if (spot.element.isConnected) { return spot.element; }
  const byId = spot.id && document.getElementById(spot.id);
  if (byId) { return byId; }
  const like = [...document.querySelectorAll(`#main ${spot.tag}`)].filter((element) => element.type === spot.type
    && element.name === spot.name && labelOf(element) === spot.label && isFocusableElement(element));
  if (like.length === 1 && (spot.label || spot.name)) { return like[0]; }
  // a chip goes with its filter, and the button of the filters counts them: that button is next to where they were
  return spot.bar === undefined ? null
    : document.querySelector(`[data-filter-compact-bar="${CSS.escape(spot.bar)}"] [data-filter-sheet-open]`);
}

/** Puts the focus back on {@code spot}; answers whether there is something that stands for it. */
export function returnTo(spot) {
  const element = spot && standIn(spot);
  if (!element || !isFocusableElement(element)) { return false; }
  if (document.activeElement !== element) {
    element.focus({ preventScroll: true });
    if (spot.caret && element.matches("input, textarea") && element.selectionStart !== null) {
      element.setSelectionRange(...spot.caret);
    }
  }
  return document.activeElement === element;
}
