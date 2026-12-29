// SPDX-License-Identifier: AGPL-3.0-or-later

// The status change of a record: the form is sent once (a second submit is dropped until the write fails or the dialog
// closes); a completion without a passing verification, a met test scope or checked work rules is announced before it
// is sent, with the waiver reasons it offers and a button named after it; a refused completion takes the focus.

import { sendOnce } from "./modal.js";
import { wasKept } from "./parts.js";

/** What stands against a completion: the note of each gate, the reason that passes it and the button that names it. */
const GATES = [
  { note: "status-verification-note", field: "status-waiver-field", waiver: "status-waiver", label: "labelWaived" },
  { note: "status-tests-note", field: "status-tests-waiver-field", waiver: "status-tests-waiver", label: "labelTestsWaived" },
  { note: "status-rules-note", field: "status-rules-waiver-field", waiver: "status-rules-waiver", label: "labelRulesWaived" },
];

function connectCompletionNotes(statusForm, statusTarget, signal) {
  const gates = GATES.map((gate) => ({
    note: document.getElementById(gate.note),
    field: document.getElementById(gate.field),
    waiver: document.getElementById(gate.waiver),
    label: gate.label,
  })).filter((gate) => gate.note);
  if (gates.length === 0) { return; }
  const submit = document.getElementById("status-submit");
  const sync = () => {
    let label = "labelDefault";
    for (const gate of gates) {
      const completing = statusTarget.value === gate.note.dataset.completionState;
      gate.note.hidden = !completing;
      if (gate.field) { gate.field.hidden = !completing; }
      if (label === "labelDefault" && completing && gate.waiver?.value.trim()) { label = gate.label; }
    }
    if (submit && statusForm?.dataset.submitting !== "true") {
      submit.textContent = submit.dataset[label] ?? submit.dataset.labelDefault;
    }
  };
  statusTarget.addEventListener("change", sync, { signal });
  for (const gate of gates) { gate.waiver?.addEventListener("input", sync, { signal }); }
  sync();
}

/** Connects the status change form of the page. */
export function connectStatusChange(signal) {
  const statusForm = document.getElementById("status-change-form");
  if (statusForm) { sendOnce(statusForm, signal); }
  const statusTarget = document.getElementById("status-to");
  if (statusTarget) { connectCompletionNotes(statusForm, statusTarget, signal); }
  // the first gate that refused the completion; the others follow it on the page
  const refused = document.querySelector("#status-verification-refused, #status-tests-refused, #status-rules-refused");
  if (refused && !wasKept(refused)) { refused.focus(); }
}
