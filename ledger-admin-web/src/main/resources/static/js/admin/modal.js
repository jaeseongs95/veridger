// SPDX-License-Identifier: AGPL-3.0-or-later

// The native <dialog> modals of the admin pages: opening from a trigger ([data-modal-open]) with the trigger's data filled
// into the dialog by the feature that owns it, the scroll lock, the guard of a Korean IME composition and of a submitting
// dialog, the confirmation before unsaved edits are dropped, and the focus that goes back to the trigger when a dialog closes.

import { message, syncScrollLock, isComposingKey } from "./dom.js";
import { menuButtonOf } from "./menu.js";
import { wasKept } from "./parts.js";

// The element that opened each dialog: the focus goes back to it when the dialog closes.
const dialogTriggers = new WeakMap();
// What a feature fills into its dialog from the trigger's data before the dialog opens, by dialog id.
const openers = new Map();
// The element a Korean (or other) IME composition was started in, until it ends or loses the focus.
let composingIn = null;

// The dialog whose form was sent last and the name of the button that had opened it: when the form is refused, the page is
// drawn anew with the dialog open, and the focus goes back to that button of the new page.
let sentFrom = null;

const nameOf = (button) => button.getAttribute("aria-label") || button.textContent.trim();

function openerOfRefused(dialog) {
  if (sentFrom?.dialog !== dialog.id) { return null; }
  const named = Array.from(document.querySelectorAll("#main button")).filter((button) => nameOf(button) === sentFrom.opener);
  return named.length === 1 ? named[0] : null;
}

/**
 * Whether an IME composition is open on the page. An input that is removed during its composition sends no event of the end, so
 * the composition counts only while its input still has the focus.
 */
export function isImeComposing() {
  return composingIn !== null && composingIn === document.activeElement;
}

/**
 * Registers {@code fill(trigger, dialog)} for the dialog {@code id}: it runs when a trigger opens that dialog, after the
 * errors of a previous attempt are cleared. With {@code afterParent}, it runs once the dialog that held the trigger is
 * closed (when the trigger does not keep it open). A {@code fill} that holds elements of the page is registered with the
 * {@code signal} of that page, and is forgotten with it.
 */
export function onModalOpen(id, fill, { afterParent = false, signal } = {}) {
  const opener = { fill, afterParent };
  openers.set(id, opener);
  signal?.addEventListener("abort", () => {
    if (openers.get(id) === opener) { openers.delete(id); }
  }, { once: true });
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

function clearModalStatus(dialog) {
  const modalStatus = dialog.querySelector("[data-modal-status]");
  if (modalStatus) {
    modalStatus.hidden = true;
    modalStatus.textContent = "";
  }
  dialog.querySelector("[data-dirty-confirm]")?.remove();
}

/**
 * Marks {@code dialog} as holding stored values that cannot be read, or no longer: while it does, its status line says so
 * (one sentence for every dialog) and its submit buttons are disabled, since saving would replace what was stored.
 */
export function setUnreadable(dialog, unreadable) {
  dialog.querySelectorAll('button[type="submit"]').forEach((button) => { button.disabled = unreadable; });
  const status = dialog.querySelector("[data-modal-status]");
  if (!status) { return; }
  if (unreadable) {
    status.textContent = message("storedUnreadable",
      "The stored values cannot be read. Reload the page before saving: saving now would replace them.");
    status.hidden = false;
  } else if (dialog.dataset.unreadable === "true") {
    status.hidden = true;
    status.textContent = "";
  }
  if (unreadable) { dialog.dataset.unreadable = "true"; }
  else { delete dialog.dataset.unreadable; }
}

function hasDirtyGuard(dialog) {
  return dialog.dataset.dirty === "true"
    && !dialog.hasAttribute("data-filter-sheet")
    && !dialog.querySelector("form[data-confirm-form]");
}

function promptDirtyClose(dialog) {
  const body = dialog.querySelector(".modal-body");
  if (!body) { closeModal(dialog, { force: true }); return; }
  let banner = dialog.querySelector("[data-dirty-confirm]");
  if (!banner) {
    banner = document.createElement("div");
    banner.className = "alert alert-warning";
    banner.dataset.dirtyConfirm = "";
    banner.setAttribute("role", "alert");

    const text = document.createElement("p");
    text.textContent = message("dirtyMessage", "You have unsaved changes. Discard them and close?");
    banner.appendChild(text);

    const actions = document.createElement("div");
    actions.dataset.dirtyActions = "";

    const discardBtn = document.createElement("button");
    discardBtn.type = "button";
    discardBtn.className = "danger btn-sm";
    discardBtn.textContent = message("dirtyDiscard", "Discard and close");
    discardBtn.addEventListener("click", () => closeModal(dialog, { force: true }));

    const keepBtn = document.createElement("button");
    keepBtn.type = "button";
    keepBtn.className = "secondary btn-sm";
    keepBtn.dataset.dirtyKeep = "";
    keepBtn.textContent = message("dirtyKeep", "Keep editing");
    keepBtn.addEventListener("click", () => {
      banner.remove();
      dialog.querySelector('.modal-body input:not([type="hidden"]):not([disabled]), .modal-body textarea:not([disabled]), .modal-body select:not([disabled])')?.focus();
    });

    actions.append(keepBtn, discardBtn);
    banner.appendChild(actions);
    body.prepend(banner);
  }
  // Enter pressed once more must not drop what was typed: the focus is on the button that keeps it
  banner.querySelector("[data-dirty-keep]").focus();
}

/**
 * Opens {@code dialog} as a modal and puts the focus inside it; the focus goes back to {@code triggerEl} on close. What the
 * feature that owns the dialog wrote into its status line (a record that cannot be read) stays: the line of an earlier
 * attempt was emptied when the dialog closed.
 */
export function openModal(dialog, triggerEl) {
  if (!dialog) { return; }
  dialog.querySelector("[data-dirty-confirm]")?.remove();
  delete dialog.dataset.dirty;
  // an entry of a menu is gone with the menu: the focus goes back to the button of the menu
  dialogTriggers.set(dialog, menuButtonOf(triggerEl) || triggerEl || null);
  if (!dialog.open) {
    if (typeof dialog.showModal === "function") {
      dialog.showModal();
    } else {
      dialog.setAttribute("open", "");
    }
  }
  syncScrollLock();
  // measure before initial focus so focus scrolling already clears a sticky dialog footer
  dialog.querySelectorAll(".modal-body .modal-footer").forEach(measureStickyBar);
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

/**
 * Sends {@code form} once: a second submit is dropped while it is sent, its submit buttons are disabled (showing their
 * data-busy-text), and the dialog that holds it is locked with its close buttons disabled, until the write fails or the
 * dialog closes. "veridger:write-failed" on the form says that nothing was written: the request failed, or the navigation
 * refused it because another write was still being sent. {@code onLock(locked)} shows more of the state (a status line).
 */
export function sendOnce(form, signal, onLock = () => {}) {
  const dialog = form.closest("dialog");
  const idleTexts = new Map();
  const setLocked = (locked) => {
    form.querySelectorAll('button[type="submit"]').forEach((button) => {
      button.disabled = locked;
      if (locked) {
        idleTexts.set(button, button.textContent);
        if (button.dataset.busyText) { button.textContent = button.dataset.busyText; }
      } else if (idleTexts.has(button)) {
        button.textContent = idleTexts.get(button);
      }
    });
    if (dialog) {
      if (locked) { dialog.dataset.modalLocked = "true"; }
      else { delete dialog.dataset.modalLocked; }
      dialog.querySelectorAll("[data-modal-close]").forEach((btn) => { btn.disabled = locked; });
    }
    onLock(locked);
  };
  const reset = () => {
    if (form.dataset.submitting !== "true") { return; }
    delete form.dataset.submitting;
    setLocked(false);
  };
  form.addEventListener("veridger:write-failed", reset, { signal });
  // the close event comes after the close: a dialog that was opened again meanwhile keeps the lock of its new submit
  dialog?.addEventListener("close", () => { if (!dialog.open) { reset(); } }, { signal });
  form.addEventListener("submit", (event) => {
    if (form.dataset.submitting === "true") { event.preventDefault(); }
  }, { capture: true, signal });
  // the lock comes after the other listeners of the form: a submit that one of them held back is not sent
  form.addEventListener("submit", (event) => {
    if (event.defaultPrevented) { return; }
    form.dataset.submitting = "true";
    setLocked(true);
  }, { signal });
}

/** Whether {@code el} is on the page and can take the focus now. */
export function isFocusableElement(el) {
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

// What every closed dialog leaves behind, however it was closed: no status line, no unsaved edits, its form as the page sent
// it (data-reset-on-close), the page scrollable again and the focus back on the trigger.
function settleClosed(dialog) {
  clearModalStatus(dialog);
  delete dialog.dataset.dirty;
  if (dialog.hasAttribute("data-reset-on-close")) {
    dialog.querySelector("form")?.reset();
  }
  syncScrollLock();
  focusTrigger(dialog);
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
  if (typeof dialog.close === "function") {
    dialog.close();
  } else {
    dialog.removeAttribute("open");
  }
  settleClosed(dialog);
}

/** Binds the dirty tracking, the Escape and backdrop handling and the focus return of {@code dialog} (once). */
export function bindDialogBehavior(dialog) {
  if (dialog.dataset.modalBound === "true") { return; }
  dialog.dataset.modalBound = "true";
  // what happens in a dialog inside this one (the confirmation that a card opens) is that dialog's own
  const own = (event) => event.target instanceof Element && event.target.closest("dialog") === dialog;
  const markDirty = (event) => {
    if (dialog.open && own(event) && event.target.closest("form")) {
      dialog.dataset.dirty = "true";
    }
  };
  dialog.addEventListener("input", markDirty);
  dialog.addEventListener("change", markDirty);
  // edits that are being sent are no unsaved edits, until the write turns out not to have been done
  let sentEdits = false;
  dialog.addEventListener("submit", (event) => {
    if (event.defaultPrevented || !own(event)) { return; }
    sentEdits = dialog.dataset.dirty === "true";
    delete dialog.dataset.dirty;
    const opener = dialogTriggers.get(dialog);
    sentFrom = opener ? { dialog: dialog.id, opener: nameOf(opener) } : null;
  });
  dialog.addEventListener("veridger:write-failed", (event) => {
    if (!own(event)) { return; }
    if (sentEdits) { dialog.dataset.dirty = "true"; }
    sentEdits = false;
  });
  // The browser closes a dialog by itself too (Escape, a form of method dialog). The event comes after the close: a dialog
  // that was opened again meanwhile keeps what it was opened with.
  dialog.addEventListener("close", () => {
    if (!dialog.open) { settleClosed(dialog); }
  });
  // Protect Korean IME composition, submitting dialogs, and unsaved form edits from closing dialog on Escape
  dialog.addEventListener("cancel", (event) => {
    if (isImeComposing() || isModalLocked(dialog)) {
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
  dialog.querySelectorAll(".alert-danger:not([data-modal-status]), .field-error, [data-spa-write-error]")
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

/** The scroll container whose --sticky-bar-room tracks the height of {@code bar}. */
function scrollerOfStickyBar(bar) {
  return bar.classList.contains("modal-footer") ? bar.closest(".modal-body") : document.documentElement;
}

function measureStickyBar(bar) {
  const scroller = scrollerOfStickyBar(bar);
  if (!scroller) { return; }
  const height = bar.getBoundingClientRect().height;
  // hidden bars (such as closed dialogs) measure 0; leave the CSS fallback intact instead of writing 0px
  if (height > 0) {
    scroller.style.setProperty("--sticky-bar-room", `${Math.ceil(height)}px`);
  } else {
    scroller.style.removeProperty("--sticky-bar-room");
  }
}

/**
 * Keeps a focused element out from under a bar that sticks to the bottom of what scrolls: the footer of a dialog (inside
 * its scrolling body) and the decision bar of the consent page (on the page); and out from under the bar of the chosen
 * milestones, which sticks to the top. Their height changes with the width (the buttons wrap) and the zoom, so it is
 * measured, and the scroll padding of the scroller (--sticky-bar-room) follows it.
 */
function connectStickyBarRoom(signal) {
  if (typeof ResizeObserver !== "function") { return; }
  const bars = document.querySelectorAll(".modal-body .modal-footer, .oauth-consent-actions, .milestone-selection");
  const observer = new ResizeObserver((entries) => {
    entries.forEach((entry) => measureStickyBar(entry.target));
  });
  bars.forEach((bar) => observer.observe(bar));
  signal.addEventListener("abort", () => {
    observer.disconnect();
    bars.forEach((bar) => {
      const scroller = scrollerOfStickyBar(bar);
      if (scroller instanceof HTMLElement) { scroller.style.removeProperty("--sticky-bar-room"); }
    });
    document.documentElement.style.removeProperty("--sticky-bar-room");
  }, { once: true });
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
  openModal(dialog, effectiveTrigger);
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
  Object.entries(data).forEach(([name, value]) => { trigger.dataset[name] = String(value); });
  document.getElementById("main").appendChild(trigger);
  openFromTrigger(trigger);
  trigger.remove();
  const dialog = document.getElementById(dialogId);
  if (dialog && returnFocus) { dialogTriggers.set(dialog, returnFocus); }
}

/** Connects the IME guard, the triggers and the close buttons of the page's dialogs. */
export function connectModals(signal) {
  composingIn = null;
  connectStickyBarRoom(signal);
  const listen = (name, handler) => document.addEventListener(name, handler, { signal });
  listen("compositionstart", (event) => { composingIn = event.target; });
  listen("compositionend", () => { composingIn = null; });
  listen("focusout", () => { composingIn = null; });
  // Prevent accidental form submission while composing Korean/CJK IME input
  listen("keydown", (event) => {
    if (event.key === "Enter" && (isImeComposing() || isComposingKey(event))) {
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
    if (!trigger) { return; }
    // a link to what its dialog holds opens the dialog only: the browser would go to the fragment, which is no place that takes
    // the focus, and take the focus out of the dialog
    if (trigger instanceof HTMLAnchorElement) { event.preventDefault(); }
    openFromTrigger(trigger);
  });
}

/**
 * Opens every dialog that the page flags with data-open-on-load="true" (a form that came back with errors, a preview); what a
 * refused form holds was not saved, so its dialog starts with unsaved edits. Without such a dialog, the focus goes to the first
 * input of the page that the server marked as wrong.
 */
export function connectAutoOpen() {
  const autoOpenModals = [...document.querySelectorAll('dialog.modal-dialog[data-open-on-load="true"]')]
    .filter((dialog) => !wasKept(dialog));
  autoOpenModals.forEach((dialog) => {
    openModal(dialog, openerOfRefused(dialog));
    // the card of a record holds nothing typed: what a dialog inside it refused is that dialog's
    if (dialog.matches(".card-dialog:not(.modal-dialog-sheet)")) { return; }
    if (dialog.querySelector('[data-refusal], [aria-invalid="true"]')) { dialog.dataset.dirty = "true"; }
  });
  sentFrom = null;
  if (autoOpenModals.length === 0) {
    const firstInvalid = document.querySelector('main [aria-invalid="true"]');
    if (firstInvalid && typeof firstInvalid.focus === "function" && !firstInvalid.closest("dialog") && !wasKept(firstInvalid)) {
      firstInvalid.focus({ preventScroll: false });
    }
  }
}
