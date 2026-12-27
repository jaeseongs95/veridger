// SPDX-License-Identifier: AGPL-3.0-or-later

// The system updates page: immediate feedback when an update is started (the dialog is locked until the write fails or the
// dialog closes), and a light status poll while the update is staged or waits for the host updater. When the state changes, the
// browser loads the page anew: another version of the server brings its own scripts and styles. The poll ends with the page, and
// the loading bar does not show for it, since nobody waits for one of its requests.

import { UPDATE_STATE } from "./states.js";
import { sendOnce } from "./modal.js";

const POLL_MS = 2000;
const POLL_MAX_MS = 15000;

function connectApplyForm(applyUpdateForm, signal) {
  const statusEl = applyUpdateForm.closest("dialog")?.querySelector("[data-update-modal-status]");
  sendOnce(applyUpdateForm, signal, (locked) => {
    if (!statusEl) { return; }
    if (!locked) {
      statusEl.textContent = "";
      statusEl.hidden = true;
    } else if (applyUpdateForm.dataset.submittingStatus) {
      statusEl.textContent = applyUpdateForm.dataset.submittingStatus;
      statusEl.hidden = false;
    }
  });
}

/**
 * The update status in {@code res}. An answer that holds no state is refused like one that is no JSON.
 * @returns {Promise<{state: string, currentVersion: (string|undefined)}>}
 */
async function readSnapshot(res) {
  const snap = await res.json();
  if (!snap?.state) { throw new SyntaxError("The answer holds no update state"); }
  return snap;
}

function connectStatusPoll(updateCard, signal) {
  const initialState = updateCard.dataset.updateState || "";
  const initialVersion = updateCard.dataset.updateVersion || "";
  if (!Object.values(UPDATE_STATE).includes(initialState)) { return; }
  const statusUrl = updateCard.dataset.updateStatusUrl;
  const progressText = updateCard.querySelector("[data-update-progress] p");
  const waitingText = progressText?.textContent ?? "";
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
  const tell = (text) => {
    if (progressText && text && progressText.textContent !== text) { progressText.textContent = text; }
  };
  const backOff = (text) => {
    pollFailures = Math.min(pollFailures + 1, 4);
    tell(text);
    return Math.min(POLL_MS * Math.pow(2, pollFailures - 1), POLL_MAX_MS);
  };
  const notRead = (status) => (updateCard.dataset.updatePollFailed || "").replace("{0}", String(status));
  const schedule = (delay) => {
    if (!pollAbort.signal.aborted) { timerId = window.setTimeout(poll, delay); }
  };
  const poll = async () => {
    if (pollAbort.signal.aborted) { return; }
    let status = 0;
    try {
      const res = await fetch(statusUrl, {
        cache: "no-store",
        headers: { Accept: "application/json" },
        signal: pollAbort.signal
      });
      status = res.status;
      if (res.status === 401 || res.status === 403 || res.redirected) {
        triggerReload({ state: "UNAUTHORIZED", status: res.status });
        return;
      }
      let delay = POLL_MS;
      if (res.ok) {
        const snap = await readSnapshot(res);
        pollFailures = 0;
        tell(waitingText);
        if (snap.state !== initialState || (snap.currentVersion && snap.currentVersion !== initialVersion)) {
          triggerReload(snap);
          return;
        }
      } else {
        console.warn("The update status was refused; backing off", res.status);
        delay = backOff(res.status >= 500 ? updateCard.dataset.updateRestarting : notRead(res.status));
      }
      schedule(delay);
    } catch (err) {
      if (pollAbort.signal.aborted) { return; }
      console.warn("Update status poll failed; backing off", err);
      // an answer that arrived but is no status comes from a running server; only a lost connection means a restart
      schedule(backOff(err instanceof SyntaxError ? notRead(status) : updateCard.dataset.updateRestarting));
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
