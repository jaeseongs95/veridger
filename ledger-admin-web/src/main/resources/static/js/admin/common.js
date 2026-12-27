// SPDX-License-Identifier: AGPL-3.0-or-later

// Small behaviors that any page may use: the back button of the error page, one-click copy to the clipboard, the UTF-8
// length limit of an input, and the collapse of a very long code or JSON block.

import { appBase, isSafeInternalHref, message, showToast } from "./dom.js";

// The back button of the error page: back in the history while the entry before this page is of this origin (the browser
// tells it as canGoBack), else to its fallback, the start page. The history may also lead back to another site.
function connectBackButtons(signal) {
  document.querySelectorAll("[data-go-back]").forEach((btn) => {
    btn.addEventListener("click", () => {
      if (window.navigation?.canGoBack) {
        window.history.back();
        return;
      }
      const fallback = btn.dataset.fallback;
      window.location.assign(isSafeInternalHref(fallback) ? fallback : appBase());
    }, { signal });
  });
}

// One-click clipboard copy ([data-copy] or [data-copy-target]) with a polite toast.
function connectCopy(signal) {
  document.addEventListener("click", (event) => {
    const btn = event.target.closest("[data-copy], [data-copy-target]");
    if (!btn) { return; }
    let text = btn.dataset.copy;
    if (text === undefined && btn.dataset.copyTarget) {
      const target = document.getElementById(btn.dataset.copyTarget);
      text = target ? target.textContent.trim() : "";
    }
    if (!text) { return; }
    const copiedMsg = btn.dataset.copied || message("copied", "Copied");
    const failedMsg = btn.dataset.copyFailed || message("copyFailed", "Copy failed");
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(
        () => showToast(copiedMsg),
        (err) => {
          console.warn("The browser refused the copy to the clipboard", err);
          showToast(failedMsg);
        }
      );
    } else {
      showToast(failedMsg);
    }
  }, { signal });
}

/**
 * The whole value of the choice in the line under a list that may be too narrow for it (select[data-choice-text], the id of the
 * line): paths that differ only at their end look the same when the end is cut off.
 */
export function connectChoiceText(select, signal) {
  const line = document.getElementById(select.dataset.choiceText);
  const show = () => { line.textContent = select.value; };
  select.addEventListener("change", show, { signal });
  show();
}

/** Connects the back buttons and the copy buttons of the page. */
export function connectCommon(signal) {
  connectBackButtons(signal);
  connectCopy(signal);
}

/** Shows only the first 40 lines of a block of more than 400 lines, with a toggle; no nested vertical scroll. */
export function connectCodePreviews() {
  document.querySelectorAll("#main pre").forEach((pre) => {
    if (pre.dataset.previewBound === "true") { return; }
    const fullText = pre.textContent || "";
    const lines = fullText.split(/\r?\n/);
    if (lines.length <= 400) { return; }
    pre.dataset.previewBound = "true";
    const previewText = lines.slice(0, 40).join("\n");
    let expanded = false;
    pre.textContent = previewText;

    const wrap = document.createElement("div");
    wrap.className = "code-preview-block";
    pre.parentNode.insertBefore(wrap, pre);
    wrap.appendChild(pre);

    const toggle = document.createElement("button");
    toggle.type = "button";
    toggle.className = "secondary btn-sm code-preview-toggle";
    const showAllLabel = message("previewShowAll", "Show all ({0} lines)").replace("{0}", String(lines.length));
    const collapseLabel = message("previewCollapse", "Show first 40 lines");
    toggle.textContent = showAllLabel;
    toggle.setAttribute("aria-expanded", "false");
    toggle.addEventListener("click", () => {
      expanded = !expanded;
      pre.textContent = expanded ? fullText : previewText;
      toggle.textContent = expanded ? collapseLabel : showAllLabel;
      toggle.setAttribute("aria-expanded", String(expanded));
    });
    wrap.appendChild(toggle);
  });
}
