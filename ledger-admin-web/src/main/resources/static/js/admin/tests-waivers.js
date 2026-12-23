// SPDX-License-Identifier: AGPL-3.0-or-later

// The waivers of the test cases: the decision dialog of a waiver request, and the carry-over dialog, whose source milestone
// starts different from its target.

import { onModalOpen } from "./modal.js";

onModalOpen("modal-waiver-decide", (trigger) => {
  const form = document.getElementById("waiver-decide-form");
  const subtitle = document.getElementById("modal-waiver-decide-subtitle");
  const versionInput = document.getElementById("waiver-decide-version");
  const opKeyInput = document.getElementById("waiver-decide-opkey");
  const reasonInput = document.getElementById("waiver-decide-reason");
  // the attribute, not the property: a field named "action" would hide the property of the form
  if (form && trigger.dataset.waiverAction) { form.setAttribute("action", trigger.dataset.waiverAction); }
  if (subtitle) {
    subtitle.textContent = [trigger.dataset.waiverCase, trigger.dataset.waiverTitle].filter(Boolean).join(" — ");
  }
  if (versionInput && trigger.dataset.waiverVersion != null) { versionInput.value = trigger.dataset.waiverVersion; }
  if (opKeyInput && trigger.dataset.waiverOpkey != null) { opKeyInput.value = trigger.dataset.waiverOpkey; }
  if (reasonInput) { reasonInput.value = ""; }
});

onModalOpen("modal-tests-carry-over", () => {
  const fromSel = document.getElementById("carry-from-ms");
  const toSel = document.getElementById("carry-to-ms");
  if (fromSel && toSel && fromSel.value === toSel.value && fromSel.options.length >= 2) {
    const alt = Array.from(fromSel.options).find((opt) => opt.value !== toSel.value);
    if (alt) { fromSel.value = alt.value; }
  }
});
