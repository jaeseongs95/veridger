// SPDX-License-Identifier: AGPL-3.0-or-later

// Confirmation of a dangerous action: the typed-name confirmation (the confirm button stays disabled until the text typed is
// the name shown, compared once a Korean IME composition has ended; Enter while composing never sends the form), and the
// reusable confirmation dialog of a form that carries data-confirm-title.

import { isComposingKey, onSettledInput } from "./dom.js";
import { closeModal, openModal } from "./modal.js";

/** Enables the confirm button of {@code form} only while the typed name equals the expected one. */
export function syncConfirmName(form) {
  const input = form.querySelector("[data-confirm-name]");
  const submit = form.querySelector("[data-confirm-submit]");
  if (!input || !submit) { return; }
  const matches = input.value.trim() !== "" && input.value.trim() === (input.dataset.expected || "").trim();
  submit.disabled = !matches;
}

/** Empties the typed-name input {@code id} and expects {@code expected} in it. */
export function expectName(id, expected) {
  const confirmInput = document.getElementById(id);
  if (!confirmInput) { return; }
  confirmInput.value = "";
  confirmInput.dataset.expected = expected;
  confirmInput.removeAttribute("aria-invalid");
  syncConfirmName(confirmInput.form);
}

/** Connects a typed-name confirmation form (form[data-confirm-form]). */
export function connectConfirmName(form, signal) {
  const input = form.querySelector("[data-confirm-name]");
  const submit = form.querySelector("[data-confirm-submit]");
  if (!input || !submit) { return; }
  const composing = onSettledInput(input, () => syncConfirmName(form), signal);
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter" && (composing() || isComposingKey(event))) { event.preventDefault(); }
  }, { signal });
  form.addEventListener("submit", (event) => {
    syncConfirmName(form);
    if (composing() || submit.disabled) { event.preventDefault(); }
  }, { signal });
  syncConfirmName(form);
}

/**
 * Asks before a form with data-confirm-title is sent (the capture phase runs before the SPA navigation takes the event);
 * once accepted, the form is sent again with the button that sent it.
 */
export function connectConfirmAction(signal) {
  const confirmActionDialog = document.getElementById("modal-confirm-action");
  if (!confirmActionDialog) { return; }
  let pendingConfirmForm = null;
  let pendingConfirmSubmitter = null;
  const titleEl = document.getElementById("modal-confirm-action-title");
  const bodyEl = document.getElementById("modal-confirm-action-body");
  const cancelBtn = confirmActionDialog.querySelector("[data-confirm-cancel]");
  const acceptBtn = confirmActionDialog.querySelector("[data-confirm-accept]");
  // the dialog's own title and button label, put back for a form that names none (else those of the last form would stay);
  // the dialog outlives the pages, so they are kept on it before a form replaces them
  const own = confirmActionDialog.dataset;
  own.defaultTitle ??= titleEl?.textContent ?? "";
  own.defaultAcceptLabel ??= acceptBtn?.textContent ?? "";
  // closing the dialog in any way but accepting (cancel, Escape, the close button) forgets the form it asked about
  confirmActionDialog.addEventListener("close", () => {
    if (confirmActionDialog.open) { return; }
    pendingConfirmForm = null;
    pendingConfirmSubmitter = null;
  }, { signal });

  document.addEventListener("submit", (event) => {
    const form = event.target;
    if (!(form instanceof HTMLFormElement) || !form.hasAttribute("data-confirm-title")) { return; }
    if (form.dataset.confirmAccepted === "1") {
      delete form.dataset.confirmAccepted;
      return;
    }
    event.preventDefault();
    event.stopImmediatePropagation();
    pendingConfirmForm = form;
    pendingConfirmSubmitter = event.submitter || null;
    if (titleEl) { titleEl.textContent = form.dataset.confirmTitle.trim() || own.defaultTitle; }
    if (bodyEl) { bodyEl.textContent = (form.dataset.confirmBody ?? "").trim(); }
    if (acceptBtn) { acceptBtn.textContent = (form.dataset.confirmSubmit ?? "").trim() || own.defaultAcceptLabel; }
    openModal(confirmActionDialog, event.submitter || form);
    if (cancelBtn) { cancelBtn.focus(); }
  }, { capture: true, signal });

  if (!acceptBtn) { return; }
  // the dialog closes before the form is sent and forgets the form at once, so a second press sends nothing
  acceptBtn.addEventListener("click", () => {
    const targetForm = pendingConfirmForm;
    const targetSubmitter = pendingConfirmSubmitter;
    pendingConfirmForm = null;
    pendingConfirmSubmitter = null;
    // only an open confirmation is accepted: once it was closed (its close event comes later, or never for a dialog
    // closed through its open attribute) the form it asked about is forgotten
    const wasOpen = confirmActionDialog.open;
    closeModal(confirmActionDialog, { force: true });
    if (!targetForm || !wasOpen) { return; }
    // the mark lets exactly this one submit through: a submit that the browser's own validation stops never fires its
    // event, so the mark is taken away again right after, and the next submit asks again
    targetForm.dataset.confirmAccepted = "1";
    try {
      if (targetSubmitter && targetForm.contains(targetSubmitter)) {
        targetForm.requestSubmit(targetSubmitter);
      } else {
        targetForm.requestSubmit();
      }
    } finally {
      delete targetForm.dataset.confirmAccepted;
    }
  }, { signal });
}
