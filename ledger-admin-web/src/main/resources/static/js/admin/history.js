// SPDX-License-Identifier: AGPL-3.0-or-later

// The history and attachments of the records: the changes of a history row as a count that opens the formatted JSON in a
// dialog, and the attachment view of a row loaded into a dialog (or its single file downloaded directly). A request that
// fails says so in the dialog.

import { parseJsonObject, reasonOf, refusalOf } from "./dom.js";
import { redrawWrap } from "./grid.js";
import { closeModal, openModal } from "./modal.js";
import { whileWaiting } from "./progress.js";

function showNone(cell) {
  const muted = document.createElement("span");
  muted.className = "muted";
  muted.textContent = cell.dataset.noneLabel || "—";
  cell.replaceChildren(muted);
}

function openHistoryJson(trigger, formattedJson, rowMeta) {
  const dialog = document.getElementById("modal-history-json");
  const pre = document.getElementById("history-json-pre");
  if (!dialog || !pre) { return; }
  pre.textContent = formattedJson;
  const meta = document.getElementById("history-json-meta");
  if (meta) {
    meta.textContent = rowMeta || "";
    meta.hidden = !rowMeta;
  }
  const copy = document.getElementById("history-json-copy");
  if (copy) {
    copy.dataset.copy = formattedJson;
  }
  openModal(dialog, trigger);
  dialog.querySelector("[data-modal-close]")?.focus();
}

// The changes of each history row ([data-changes-json]): none, or a button with their count; a payload that is no JSON
// object stays as the server wrote it. A grid measured its columns before the buttons were there, so the grids of the
// changed cells lay their columns out again.
function enhanceHistoryChangeCells() {
  const changedWraps = new Set();
  document.querySelectorAll("[data-changes-json]").forEach((cell) => {
    if (cell.dataset.changesReady === "true") { return; }
    cell.dataset.changesReady = "true";
    const wrap = cell.closest(".table-wrap");
    if (wrap) { changedWraps.add(wrap); }
    const raw = (cell.dataset.changesPayload !== undefined ? cell.dataset.changesPayload : cell.textContent).trim();
    delete cell.dataset.changesPayload;
    if (!raw || raw === "{}") {
      showNone(cell);
      return;
    }
    // changes that cannot be read stay as their text (the failure is logged)
    const read = parseJsonObject(raw, "the changes of a history row");
    if (!read.ok) { return; }
    const parsed = read.value;
    const keys = Object.keys(parsed);
    if (keys.length === 0) {
      showNone(cell);
      return;
    }
    const formatted = JSON.stringify(parsed, null, 2);
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "secondary btn-sm";
    btn.setAttribute("data-open-history-json", "");
    btn.textContent = cell.dataset.changeCount.replace("{0}", String(keys.length));
    const rowMeta = [cell.dataset.rowId, cell.dataset.rowTarget, cell.dataset.rowOp, cell.dataset.rowAuthor]
      .filter(Boolean).join(" · ");
    btn.addEventListener("click", () => openHistoryJson(btn, formatted, rowMeta));
    cell.replaceChildren(btn);
  });
  changedWraps.forEach(redrawWrap);
}

/** Connects the change counts of the history rows, also of the rows a grid builds later. */
export function connectHistoryChanges(signal) {
  enhanceHistoryChangeCells();
  document.addEventListener("veridger:grids-ready", enhanceHistoryChangeCells, { signal });
}

/** Connects the attachment dialog of the page: the details of an attachment, the viewer of one file, or its download. */
export function connectAttachments(signal) {
  const attachmentDialog = document.getElementById("modal-history-attachment");
  if (!attachmentDialog) { return; }
  const body = attachmentDialog.querySelector("[data-attachment-body]");
  const title = attachmentDialog.querySelector("h2");
  let pendingTrigger;
  const showMessage = (text, role) => {
    const status = document.createElement("p");
    status.setAttribute("role", role);
    status.textContent = text;
    body.replaceChildren(status);
  };
  // The view of an attachment that the server answers with; a failed request or an answer without the view is an error.
  const attachmentView = (url, request) => whileWaiting(async () => {
    const response = await fetch(url, { signal: request, redirect: "error", headers: { "X-Veridger-Partial": "1" } });
    if (!response.ok) { throw refusalOf(response, "The view of an attachment"); }
    const content = new DOMParser().parseFromString(await response.text(), "text/html")
      .querySelector("[data-attachment-content]");
    if (!content) { throw new Error("Attachment view missing"); }
    return content;
  });
  // the request of the view that is awaited: a dialog that is closed, or a view that another click asks for, ends it, so that
  // neither the loading bar nor the busy link outlives what it was for
  let pendingRequest;
  attachmentDialog.addEventListener("close", () => pendingRequest?.abort(), { signal });
  signal.addEventListener("abort", () => pendingRequest?.abort(), { once: true });
  document.addEventListener("click", async (event) => {
    const trigger = event.target.closest("[data-attachment-url]");
    // a link opened in another tab or window goes to the page of the view
    if (!trigger || event.ctrlKey || event.metaKey || event.shiftKey) { return; }
    event.preventDefault();
    if (pendingTrigger === trigger) { return; }
    pendingTrigger = trigger;
    pendingRequest?.abort();
    const request = new AbortController();
    pendingRequest = request;
    const details = trigger.hasAttribute("data-attachment-details");
    const stale = () => signal.aborted || request.signal.aborted || pendingTrigger !== trigger
      || (details && !attachmentDialog.open);
    title.textContent = details ? attachmentDialog.dataset.detailTitle : attachmentDialog.dataset.downloadTitle;
    if (details) {
      showMessage(attachmentDialog.dataset.loading, "status");
      openModal(attachmentDialog, trigger);
    }
    trigger.setAttribute("aria-busy", "true");
    try {
      const content = await attachmentView(trigger.dataset.attachmentUrl, request.signal);
      if (stale()) { return; }
      const files = content.querySelectorAll("[data-attachment-file]");
      const download = files.length === 1 ? files[0].querySelector("a[download]") : null;
      if (!details && download) {
        body.replaceChildren(download);
        download.click();
        body.replaceChildren();
        return;
      }
      if (content.dataset.attachmentTitle) { title.textContent = content.dataset.attachmentTitle; }
      body.replaceChildren(content);
      content.dispatchEvent(new Event("veridger:attachment", { bubbles: true }));
      if (!details) { openModal(attachmentDialog, trigger); }
    } catch (err) {
      if (stale()) { return; }
      console.error("Failed to load attachment details", err);
      showMessage(reasonOf(err, attachmentDialog.dataset.error), "alert");
      if (!details) { openModal(attachmentDialog, trigger); }
    } finally {
      if (pendingTrigger === trigger) { pendingTrigger = null; }
      if (pendingRequest === request) { pendingRequest = null; }
      trigger.removeAttribute("aria-busy");
    }
  }, { signal });
}

/** Connects the dialogs that show what a list cell holds in full: the targets of a verification, the links of a project. */
export function connectCellDialogs(signal) {
  // The targets of a verification: the primary target in the row, all of them in the dialog ('+N more').
  document.addEventListener("click", (event) => {
    const targetsBtn = event.target instanceof Element ? event.target.closest("[data-open-verification-targets]") : null;
    if (!targetsBtn) { return; }
    const dialog = document.getElementById("modal-verification-targets");
    const list = document.getElementById("verification-targets-modal-list");
    const metaEl = document.getElementById("verification-targets-meta");
    const source = targetsBtn.closest(".verification-targets")?.querySelector(".verification-targets-full");
    if (!dialog || !list || !source) { return; }
    list.replaceChildren(...Array.from(source.querySelectorAll(":scope > li"), (item) => item.cloneNode(true)));
    if (metaEl) {
      const metaText = targetsBtn.dataset.targetsMeta || "";
      metaEl.textContent = metaText;
      metaEl.hidden = !metaText;
    }
    openModal(dialog, targetsBtn);
    dialog.querySelector("[data-modal-close]")?.focus();
  }, { signal });

  // The quick links of a project in a top-layer dialog (a menu in the cell would be clipped by the table frame).
  document.addEventListener("click", (event) => {
    const linksBtn = event.target instanceof Element ? event.target.closest("[data-open-project-links]") : null;
    if (!linksBtn) { return; }
    const dialog = document.getElementById("modal-project-links");
    const grid = document.getElementById("modal-project-links-grid");
    const metaEl = document.getElementById("modal-project-links-meta");
    const source = linksBtn.closest("[data-vg-cell], td")?.querySelector(".project-links-list");
    if (!dialog || !grid || !source) { return; }
    grid.replaceChildren(...Array.from(source.querySelectorAll(":scope > a"), (link) => {
      const cloned = link.cloneNode(true);
      cloned.addEventListener("click", () => closeModal(dialog, { force: true }));
      return cloned;
    }));
    if (metaEl) {
      const label = [linksBtn.dataset.projectTitle, linksBtn.dataset.projectId].filter(Boolean).join(" · ");
      metaEl.textContent = label;
      metaEl.hidden = !label;
    }
    openModal(dialog, linksBtn);
    grid.querySelector("a")?.focus();
  }, { signal });
}
