// SPDX-License-Identifier: AGPL-3.0-or-later

// The system updates page: immediate feedback when an update is started (the dialog is locked until the write fails or the
// dialog closes), and a light status poll while the update is staged or waits for the host updater; the page reloads when
// the state changes. The poll ends with the page.

const POLL_MS = 2000;
const POLL_MAX_MS = 15000;

function setApplyLocked(form, locked, defaultSubmitText) {
  const submitBtn = form.querySelector('button[type="submit"]');
  if (submitBtn) {
    submitBtn.disabled = locked;
    if (locked && submitBtn.dataset.busyText) { submitBtn.textContent = submitBtn.dataset.busyText; }
    if (!locked) { submitBtn.textContent = defaultSubmitText; }
  }
  const dialog = form.closest("dialog");
  if (!dialog) { return; }
  if (locked) { dialog.dataset.modalLocked = "true"; }
  else { delete dialog.dataset.modalLocked; }
  dialog.querySelectorAll("[data-modal-close]").forEach((btn) => { btn.disabled = locked; });
  const statusEl = dialog.querySelector("[data-update-modal-status]");
  if (!statusEl) { return; }
  if (!locked) {
    statusEl.textContent = "";
    statusEl.hidden = true;
  } else if (form.dataset.submittingStatus) {
    statusEl.textContent = form.dataset.submittingStatus;
    statusEl.hidden = false;
  }
}

function connectApplyForm(applyUpdateForm, signal) {
  const defaultSubmitText = applyUpdateForm.querySelector('button[type="submit"]')?.textContent || "";
  const reset = () => {
    delete applyUpdateForm.dataset.submitting;
    setApplyLocked(applyUpdateForm, false, defaultSubmitText);
  };
  applyUpdateForm.addEventListener("veridger:write-failed", reset, { signal });
  applyUpdateForm.closest("dialog")?.addEventListener("close", reset, { signal });
  applyUpdateForm.addEventListener("submit", (event) => {
    if (applyUpdateForm.dataset.submitting === "true") {
      event.preventDefault();
      return;
    }
    applyUpdateForm.dataset.submitting = "true";
    setApplyLocked(applyUpdateForm, true, defaultSubmitText);
  }, { capture: true, signal });
}

function connectStatusPoll(updateCard, signal) {
  const initialState = updateCard.dataset.updateState || "";
  const initialVersion = updateCard.dataset.updateVersion || "";
  if (initialState !== "STAGING" && initialState !== "PENDING") { return; }
  const statusUrl = updateCard.dataset.updateStatusUrl;
  const progressText = updateCard.querySelector("[data-update-progress] p");
  const pollAbort = new AbortController();
  let timerId = 0;
  let pollFailures = 0;
  const stopPoll = () => {
    if (timerId) { window.clearTimeout(timerId); timerId = 0; }
    pollAbort.abort();
  };
  signal.addEventListener("abort", stopPoll, { once: true });
  const triggerReload = (detail) => {
    stopPoll();
    const reloadEvent = new CustomEvent("veridger:update-reload", { bubbles: true, cancelable: true, detail });
    if (updateCard.dispatchEvent(reloadEvent)) {
      window.location.reload();
    }
  };
  const backOff = () => {
    pollFailures = Math.min(pollFailures + 1, 4);
    if (progressText && updateCard.dataset.updateRestarting) {
      progressText.textContent = updateCard.dataset.updateRestarting;
    }
    return Math.min(POLL_MS * Math.pow(2, pollFailures - 1), POLL_MAX_MS);
  };
  const schedule = (delay) => {
    if (!pollAbort.signal.aborted) { timerId = window.setTimeout(poll, delay); }
  };
  const poll = async () => {
    if (pollAbort.signal.aborted) { return; }
    try {
      const res = await fetch(statusUrl, {
        cache: "no-store",
        headers: { Accept: "application/json" },
        signal: pollAbort.signal
      });
      if (res.status === 401 || res.status === 403 || res.redirected) {
        triggerReload({ state: "UNAUTHORIZED", status: res.status });
        return;
      }
      let delay = POLL_MS;
      if (res.ok) {
        pollFailures = 0;
        const snap = await res.json();
        if (snap.state !== initialState || (snap.currentVersion && snap.currentVersion !== initialVersion)) {
          triggerReload(snap);
          return;
        }
      } else if (res.status >= 500) {
        delay = backOff();
      }
      schedule(delay);
    } catch (err) {
      if (pollAbort.signal.aborted) { return; }
      console.warn("Update status poll failed; backing off", err);
      schedule(backOff());
    }
  };
  timerId = window.setTimeout(poll, POLL_MS);
}

/** Connects the update form and the status poll of the page. */
export function connectUpdates(signal) {
  const applyUpdateForm = document.getElementById("apply-update-form");
  if (applyUpdateForm) { connectApplyForm(applyUpdateForm, signal); }
  const updateCard = document.querySelector("[data-update-status-url]");
  if (updateCard) { connectStatusPoll(updateCard, signal); }
}
