// SPDX-License-Identifier: AGPL-3.0-or-later

// The native <dialog> modals of the admin pages: opening from a trigger ([data-modal-open]) with the trigger's data filled
// into the dialog by the feature that owns it, the scroll lock, the guard of a Korean IME composition and of a submitting
// dialog, the confirmation before unsaved edits are dropped, and the focus that goes back to the trigger when a dialog closes.

import { message, syncScrollLock, isComposingKey } from "./dom.js";

// The element that opened each dialog: the focus goes back to it when the dialog closes.
const dialogTriggers = new WeakMap();
// What a feature fills into its dialog from the trigger's data before the dialog opens, by dialog id.
const openers = new Map();
let imeComposing = false;

/** Whether a Korean (or other) IME composition is open on the page. */
export function isImeComposing() {
  return imeComposing;
}

/**
 * Registers {@code fill(trigger, dialog)} for the dialog {@code id}: it runs when a trigger opens that dialog, after the
 * errors of a previous attempt are cleared. With {@code afterParent}, it runs once the dialog that held the trigger is
 * closed (when the trigger does not keep it open).
 */
export function onModalOpen(id, fill, { afterParent = false } = {}) {
  openers.set(id, { fill, afterParent });
}

/** The element that opened {@code dialog}, if any. */
export function triggerOf(dialog) {
  return dialogTriggers.get(dialog);
}

/** Shows the edit or the add title of a dialog, from the data-title-edit and data-title-add of its title element. */
export function setDialogTitle(id, edit) {
  const titleEl = document.getElementById(id);
  if (titleEl) {
    titleEl.textContent = edit ? (titleEl.dataset.titleEdit || titleEl.textContent)
      : (titleEl.dataset.titleAdd || titleEl.textContent);
  }
}

/** Makes {@code element} the one that gets the focus back when {@code dialog} closes. */
export function setTrigger(dialog, element) {
  dialogTriggers.set(dialog, element);
}

function clearModalStatus(dialog) {
  const modalStatus = dialog.querySelector("[data-modal-status]");
  if (modalStatus) {
    modalStatus.hidden = true;
    modalStatus.textContent = "";
  }
  dialog.querySelector(".modal-dirty-confirm")?.remove();
}

function hasDirtyGuard(dialog) {
  return dialog.dataset.dirty === "true"
    && !dialog.hasAttribute("data-filter-sheet")
    && !dialog.querySelector("form[data-confirm-form]");
}

function promptDirtyClose(dialog) {
  const body = dialog.querySelector(".modal-body");
  if (!body) { closeModal(dialog, { force: true }); return; }
  let banner = dialog.querySelector(".modal-dirty-confirm");
  if (!banner) {
    banner = document.createElement("div");
    banner.className = "alert alert-warning modal-dirty-confirm";
    banner.setAttribute("role", "alert");

    const text = document.createElement("p");
    text.textContent = message("dirtyMessage", "You have unsaved changes. Discard them and close?");
    banner.appendChild(text);

    const actions = document.createElement("div");
    actions.className = "modal-dirty-actions";

    const discardBtn = document.createElement("button");
    discardBtn.type = "button";
    discardBtn.className = "danger btn-sm";
    discardBtn.textContent = message("dirtyDiscard", "Discard and close");
    discardBtn.addEventListener("click", () => closeModal(dialog, { force: true }));

    const keepBtn = document.createElement("button");
    keepBtn.type = "button";
    keepBtn.className = "secondary btn-sm";
    keepBtn.textContent = message("dirtyKeep", "Keep editing");
    keepBtn.addEventListener("click", () => {
      banner.remove();
      dialog.querySelector('.modal-body input:not([type="hidden"]):not([disabled]), .modal-body textarea:not([disabled]), .modal-body select:not([disabled])')?.focus();
    });

    actions.append(discardBtn, keepBtn);
    banner.appendChild(actions);
    body.prepend(banner);
  }
  banner.querySelector("button")?.focus();
}

/**
 * Opens {@code dialog} as a modal and puts the focus inside it; the focus goes back to {@code triggerEl} on close. The
 * status line of the dialog is emptied first, unless {@code keepStatus}: a trigger empties it before the feature fills the
 * dialog, and what the feature wrote there (a record that cannot be read) must stay.
 */
export function openModal(dialog, triggerEl, { keepStatus = false } = {}) {
  if (!dialog) { return; }
  if (keepStatus) {
    dialog.querySelector(".modal-dirty-confirm")?.remove();
  } else {
    clearModalStatus(dialog);
  }
  delete dialog.dataset.dirty;
  dialogTriggers.set(dialog, triggerEl || null);
  if (!dialog.open) {
    if (typeof dialog.showModal === "function") {
      dialog.showModal();
    } else {
      dialog.setAttribute("open", "");
    }
  }
  syncScrollLock();
  // a form that came back with marked inputs puts the cursor on the first one that is wrong
  const focusable = dialog.querySelector('[aria-invalid="true"]') || dialog.querySelector("[data-initial-focus]")
    || dialog.querySelector(
      '.modal-body input:not([type="hidden"]):not([disabled]):not([readonly]), .modal-body textarea:not([disabled]), .modal-body select:not([disabled]), .modal-footer button[type="submit"]'
    );
  if (focusable) { focusable.focus(); }
}

function isModalLocked(dialog) {
  return Boolean(dialog && (dialog.dataset.modalLocked === "true"
    || dialog.querySelector('form[data-submitting="true"]')));
}

function isFocusableElement(el) {
  if (!el || typeof el.focus !== "function" || !document.contains(el)) { return false; }
  if (el.disabled || el.hidden || el.getAttribute("aria-hidden") === "true") { return false; }
  if (el.closest("[hidden]")) { return false; }
  const closedDetails = el.closest("details:not([open])");
  if (closedDetails && el.closest("summary") !== closedDetails.querySelector(":scope > summary")) {
    return false;
  }
  if (typeof el.checkVisibility === "function") {
    return el.checkVisibility({ visibilityProperty: true });
  }
  return el.getClientRects().length > 0;
}

function focusTrigger(dialog) {
  if (!dialogTriggers.has(dialog)) { return; }
  const trigger = dialogTriggers.get(dialog);
  dialogTriggers.delete(dialog);
  if (trigger && isFocusableElement(trigger)) {
    trigger.focus();
    return;
  }
  if (!trigger && dialog && dialog.id) {
    const opener = document.querySelector('[data-modal-open="' + CSS.escape(dialog.id) + '"]');
    if (opener && isFocusableElement(opener)) {
      opener.focus();
      return;
    }
  }
  const fallback = document.querySelector("#main h1, #main h2, #main");
  if (fallback) {
    if (!fallback.hasAttribute("tabindex")) { fallback.setAttribute("tabindex", "-1"); }
    fallback.focus();
  }
}

/**
 * Closes {@code dialog} unless it is locked (submitting); unsaved edits are confirmed first unless {@code force}. The focus
 * goes back to the trigger in the same task as the close: the close event comes later (Chromium fires it with the next
 * rendering frame), and until then the browser leaves the focus on whatever had it before the dialog opened.
 */
export function closeModal(dialog, { force = false } = {}) {
  if (!dialog || !dialog.open || isModalLocked(dialog)) { return; }
  if (!force && hasDirtyGuard(dialog)) {
    promptDirtyClose(dialog);
    return;
  }
  clearModalStatus(dialog);
  delete dialog.dataset.dirty;
  if (dialog.hasAttribute("data-reset-on-close")) {
    dialog.querySelector("form")?.reset();
  }
  if (typeof dialog.close === "function") {
    dialog.close();
  } else {
    dialog.removeAttribute("open");
  }
  syncScrollLock();
  focusTrigger(dialog);
}

/** Binds the dirty tracking, the Escape and backdrop handling and the focus return of {@code dialog} (once). */
export function bindDialogBehavior(dialog) {
  if (dialog.dataset.modalBound === "true") { return; }
  dialog.dataset.modalBound = "true";
  const markDirty = (event) => {
    if (dialog.open && event.target instanceof Element && event.target.closest("form")) {
      dialog.dataset.dirty = "true";
    }
  };
  dialog.addEventListener("input", markDirty);
  dialog.addEventListener("change", markDirty);
  dialog.addEventListener("submit", () => {
    delete dialog.dataset.dirty;
  });
  // Restore focus to trigger when the browser closes the dialog by itself (Escape, a form of method dialog)
  dialog.addEventListener("close", () => {
    clearModalStatus(dialog);
    delete dialog.dataset.dirty;
    syncScrollLock();
    focusTrigger(dialog);
  });
  // Protect Korean IME composition, submitting dialogs, and unsaved form edits from closing dialog on Escape
  dialog.addEventListener("cancel", (event) => {
    if (imeComposing || isModalLocked(dialog)) {
      event.preventDefault();
      return;
    }
    if (hasDirtyGuard(dialog)) {
      event.preventDefault();
      promptDirtyClose(dialog);
    }
  });
  // Backdrop click closes dialog (only when clicking directly outside content box and not locked)
  dialog.addEventListener("click", (event) => {
    if (event.target !== dialog || isModalLocked(dialog)) { return; }
    const rect = dialog.getBoundingClientRect();
    const outside = event.clientX < rect.left || event.clientX > rect.right
      || event.clientY < rect.top || event.clientY > rect.bottom;
    if (outside) { closeModal(dialog); }
  });
}

// Clears the 4xx server/SPA validation errors and aria-invalid state of a shared <dialog> that opens again.
function clearPreviousErrors(dialog) {
  dialog.querySelectorAll(".alert-danger:not([data-modal-status]):not([data-project-edit-error]), .field-error, [data-spa-write-error]")
    .forEach((el) => el.remove());
  dialog.querySelectorAll("[aria-invalid]").forEach((el) => el.removeAttribute("aria-invalid"));
  dialog.querySelectorAll("[aria-describedby]").forEach((el) => {
    const remaining = (el.getAttribute("aria-describedby") || "")
      .split(/\s+/)
      .filter((id) => id && !id.endsWith("-error"));
    if (remaining.length > 0) {
      el.setAttribute("aria-describedby", remaining.join(" "));
    } else {
      el.removeAttribute("aria-describedby");
    }
  });
  const modalStatusEl = dialog.querySelector("[data-modal-status]");
  if (modalStatusEl) {
    modalStatusEl.textContent = "";
    modalStatusEl.hidden = true;
  }
}

function openFromTrigger(trigger) {
  const modalId = trigger.dataset.modalOpen;
  const dialog = modalId ? document.getElementById(modalId) : null;
  if (!dialog) { return; }
  clearPreviousErrors(dialog);
  if (trigger.dataset.modalReset === "true") {
    dialog.querySelector("form")?.reset();
  }
  const opener = openers.get(modalId);
  if (opener && !opener.afterParent) { opener.fill(trigger, dialog); }

  const parentDialog = trigger.closest("dialog.modal-dialog");
  let effectiveTrigger = trigger;
  if (trigger.dataset.keepParent !== "true" && parentDialog && parentDialog !== dialog && parentDialog.open) {
    effectiveTrigger = dialogTriggers.get(parentDialog) || trigger;
    closeModal(parentDialog, { force: true });
  }
  if (opener && opener.afterParent) { opener.fill(trigger, dialog); }
  // clearPreviousErrors emptied the status line before the fill: what the fill wrote into it stays
  openModal(dialog, effectiveTrigger, { keepStatus: true });
}

/**
 * Opens {@code dialogId} as if a trigger with {@code data} (dataset names) inside {@code main} had been clicked, so the
 * owning feature fills the dialog; the focus then goes back to {@code returnFocus} when given.
 */
export function openWith(dialogId, data, returnFocus) {
  const trigger = document.createElement("button");
  trigger.type = "button";
  trigger.hidden = true;
  trigger.dataset.modalOpen = dialogId;
  Object.entries(data).forEach(([name, value]) => { trigger.dataset[name] = value; });
  document.getElementById("main").appendChild(trigger);
  openFromTrigger(trigger);
  trigger.remove();
  const dialog = document.getElementById(dialogId);
  if (dialog && returnFocus) { dialogTriggers.set(dialog, returnFocus); }
}

/** Connects the IME guard, the triggers and the close buttons of the page's dialogs. */
export function connectModals(signal) {
  imeComposing = false;
  const listen = (name, handler) => document.addEventListener(name, handler, { signal });
  listen("compositionstart", () => { imeComposing = true; });
  listen("compositionend", () => { imeComposing = false; });
  // Prevent accidental form submission while composing Korean/CJK IME input
  listen("keydown", (event) => {
    if (event.key === "Enter" && (imeComposing || isComposingKey(event))) {
      if (event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement) {
        event.preventDefault();
      }
    }
  });
  document.querySelectorAll("dialog.modal-dialog").forEach(bindDialogBehavior);
  // Close buttons inside modals (footer cancel buttons close immediately; header X respects dirty guard)
  listen("click", (event) => {
    const closeEl = event.target.closest("[data-modal-close]");
    if (!closeEl) { return; }
    const dialog = closeEl.closest("dialog");
    if (dialog) {
      closeModal(dialog, { force: !closeEl.classList.contains("modal-close") });
    }
  });
  listen("click", (event) => {
    const trigger = event.target.closest("[data-modal-open]");
    if (trigger) { openFromTrigger(trigger); }
  });
}

/**
 * Opens every dialog that the page flags with data-open-on-load="true" (a form that came back with errors, a preview); without
 * one, the focus goes to the first input of the page that the server marked as wrong.
 */
export function connectAutoOpen() {
  const autoOpenModals = document.querySelectorAll('dialog.modal-dialog[data-open-on-load="true"]');
  autoOpenModals.forEach((dialog) => openModal(dialog, null));
  if (autoOpenModals.length === 0) {
    const firstInvalid = document.querySelector('main [aria-invalid="true"]');
    if (firstInvalid && typeof firstInvalid.focus === "function" && !firstInvalid.closest("dialog")) {
      firstInvalid.focus({ preventScroll: false });
    }
  }
}
