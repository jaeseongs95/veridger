// SPDX-License-Identifier: AGPL-3.0-or-later

// The status change of a record: the form is sent once (a second submit is dropped until the write fails or the dialog
// closes); a completion without a passing verification, a met test scope or acknowledged work rules is announced before it
// is sent, with the waiver reasons it offers and a button named after it; a refused completion takes the focus.

/** Guards the status change form of the page against a double submit. */
function connectStatusForm(statusForm, signal) {
  const statusSubmit = document.getElementById("status-submit");
  const resetStatusForm = () => {
    delete statusForm.dataset.submitting;
    if (statusSubmit) {
      statusSubmit.disabled = false;
    }
  };
  statusForm.addEventListener("veridger:write-failed", resetStatusForm, { signal });
  statusForm.closest("dialog")?.addEventListener("close", resetStatusForm, { signal });
  statusForm.addEventListener("submit", (event) => {
    if (statusForm.dataset.submitting === "true") {
      event.preventDefault();
      return;
    }
    statusForm.dataset.submitting = "true";
    if (statusSubmit) {
      statusSubmit.disabled = true;
      if (statusSubmit.dataset.busyText) { statusSubmit.textContent = statusSubmit.dataset.busyText; }
    }
  }, { capture: true, signal });
}

function connectCompletionNotes(statusForm, statusTarget, signal) {
  const verificationNote = document.getElementById("status-verification-note");
  const testsNote = document.getElementById("status-tests-note");
  if (verificationNote || testsNote) {
    const waiverField = document.getElementById("status-waiver-field");
    const waiver = document.getElementById("status-waiver");
    const testsWaiverField = document.getElementById("status-tests-waiver-field");
    const testsWaiver = document.getElementById("status-tests-waiver");
    const submit = document.getElementById("status-submit");
    const sync = () => {
      const completingVerification = Boolean(verificationNote) && statusTarget.value === verificationNote.dataset.completionState;
      const completingTests = Boolean(testsNote) && statusTarget.value === testsNote.dataset.completionState;
      if (verificationNote) { verificationNote.hidden = !completingVerification; }
      if (waiverField) { waiverField.hidden = !completingVerification; }
      if (testsNote) { testsNote.hidden = !completingTests; }
      if (testsWaiverField) { testsWaiverField.hidden = !completingTests; }
      if (submit && statusForm?.dataset.submitting !== "true") {
        const verWaived = completingVerification && waiver && waiver.value.trim() !== "";
        const tstWaived = completingTests && testsWaiver && testsWaiver.value.trim() !== "";
        if (verWaived) {
          submit.textContent = submit.dataset.labelWaived;
        } else if (tstWaived && submit.dataset.labelTestsWaived) {
          submit.textContent = submit.dataset.labelTestsWaived;
        } else {
          submit.textContent = submit.dataset.labelDefault;
        }
      }
    };
    statusTarget.addEventListener("change", sync, { signal });
    waiver?.addEventListener("input", sync, { signal });
    testsWaiver?.addEventListener("input", sync, { signal });
    sync();
  }
  const rulesNote = document.getElementById("status-rules-note");
  if (rulesNote) {
    const syncRulesNote = () => {
      rulesNote.hidden = statusTarget.value !== rulesNote.dataset.completionState;
    };
    statusTarget.addEventListener("change", syncRulesNote, { signal });
    syncRulesNote();
  }
}

/** Connects the status change form of the page. */
export function connectStatusChange(signal) {
  const statusForm = document.getElementById("status-change-form");
  if (statusForm) { connectStatusForm(statusForm, signal); }
  const statusTarget = document.getElementById("status-to");
  if (statusTarget) { connectCompletionNotes(statusForm, statusTarget, signal); }
  document.getElementById("status-verification-refused")?.focus();
  document.getElementById("status-tests-refused")?.focus();
}
