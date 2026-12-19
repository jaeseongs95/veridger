// SPDX-License-Identifier: AGPL-3.0-or-later

// The OAuth pages: the dialogs of a manual client (edit its name and redirect addresses, revoke it), of a connection and of a
// signing key; the consent form; the credentials of a new client, shown once; and the hand-off back to the client.

import { setField, setText } from "./dom.js";
import { onModalOpen } from "./modal.js";
import { syncOAuthProjectChosen, syncSensitiveRuleWarnings } from "./scopes.js";
import { expectName } from "./confirm.js";

onModalOpen("modal-edit-client", (trigger) => {
  const editClientId = trigger.dataset.editClientId || "";
  setField("edit-client-id", editClientId);
  setText("edit-client-id-label", editClientId);
  const nameInput = document.getElementById("edit-client-name");
  if (nameInput) {
    nameInput.value = trigger.dataset.clientName || "";
    nameInput.removeAttribute("aria-invalid");
  }
  const redirectsInput = document.getElementById("edit-redirect-uris");
  if (redirectsInput) {
    redirectsInput.value = trigger.dataset.redirectUris || "";
    redirectsInput.removeAttribute("aria-invalid");
  }
});

onModalOpen("modal-revoke-client", (trigger) => {
  const name = trigger.dataset.clientName || "";
  setField("revoke-client-id", trigger.dataset.clientId || "");
  setText("revoke-client-id-label", trigger.dataset.clientId || "");
  setText("revoke-client-expected-name", name);
  const title = document.getElementById("revoke-client-title");
  if (title && title.dataset.titlePattern) { title.textContent = title.dataset.titlePattern.replace("{0}", name); }
  const impact = document.getElementById("revoke-client-impact");
  if (impact && impact.dataset.pattern) { impact.textContent = impact.dataset.pattern.replace("{0}", trigger.dataset.liveConnections || "0"); }
  expectName("revoke-client-confirm", name);
});

onModalOpen("modal-revoke-family", (trigger) => {
  setField("revoke-family-id", trigger.dataset.familyId || "");
  setText("revoke-family-id-label", trigger.dataset.familyId || "");
  setText("revoke-family-session", trigger.dataset.sessionLabel || "");
  setText("revoke-family-client", trigger.dataset.clientName || "");
});

onModalOpen("modal-retire-key", (trigger) => {
  const keyId = trigger.dataset.keyId || "";
  setField("retire-key-id", keyId);
  setText("retire-key-id-label", keyId);
  setText("retire-key-expected-name", keyId);
  expectName("retire-key-confirm", keyId);
});

/** Connects the consent form, the credentials panel of a new client and the hand-off link of the page. */
export function connectOAuth(signal) {
  const consentForm = document.getElementById("oauth-consent-form");
  if (consentForm) {
    consentForm.addEventListener("submit", () => {
      const modeInput = consentForm.querySelector('input[name="handoffMode"]');
      if (modeInput) { modeInput.value = "page"; }
    }, { signal });
    // the closed group of a project counts its chosen permissions, so a choice is visible without opening the group
    syncSensitiveRuleWarnings(consentForm);
    consentForm.addEventListener("change", (event) => {
      syncSensitiveRuleWarnings(consentForm);
      syncOAuthProjectChosen(event.target.closest?.(".oauth-project-scopes"));
    }, { signal });
  }
  // The credentials of a new client are shown once; the panel takes the focus, and a secret must be confirmed as stored
  // before the panel can be closed.
  const secretPanel = document.querySelector("[data-secret-once]");
  if (secretPanel) {
    const saved = secretPanel.querySelector("[data-secret-saved]");
    const close = secretPanel.querySelector("[data-secret-close]");
    if (saved) {
      saved.addEventListener("change", () => { close.disabled = !saved.checked; }, { signal });
    }
    close.addEventListener("click", () => {
      if (close.disabled) { return; }
      secretPanel.remove();
      document.getElementById("oauth-clients-heading")?.focus();
    }, { signal });
    if (!document.querySelector("dialog[open]")) { secretPanel.querySelector("h2")?.focus({ preventScroll: true }); }
  }
  const completeLink = document.getElementById("oauth-complete-link");
  if (completeLink && completeLink.href) {
    window.location.replace(completeLink.href);
  }
}
