// SPDX-License-Identifier: AGPL-3.0-or-later

// The loading bar at the top of the page (#nav-progress), one for everything that waits for the server: the next page, a part of
// the page, the content of a dialog, the choices of a list. It shows while at least one request is under way, whether that ends
// well, badly or not at all, and is said to a screen reader in the navigation status. An answer that comes at once shows no bar.

const SHOW_AFTER_MS = 100;

let waiting = 0;
let timer = 0;

const bar = () => document.getElementById("nav-progress");
const status = () => document.getElementById("navigation-status");

function show() {
  const element = bar();
  if (element) {
    element.hidden = false;
    // on top of an open dialog too, where the browser has popovers
    if (element.popover && !element.matches(":popover-open")) { element.showPopover(); }
  }
  const text = status();
  if (text) { text.textContent = text.dataset.loading; }
}

function hide() {
  const element = bar();
  if (element) {
    if (element.popover && element.matches(":popover-open")) { element.hidePopover(); }
    element.hidden = true;
  }
  const text = status();
  if (text) { text.textContent = ""; }
}

/** Says that a request is under way, until the function that this answers is called. */
export function startWaiting() {
  waiting += 1;
  if (waiting === 1) { timer = window.setTimeout(show, SHOW_AFTER_MS); }
  let over = false;
  return () => {
    if (over) { return; }
    over = true;
    waiting -= 1;
    if (waiting > 0) { return; }
    window.clearTimeout(timer);
    hide();
  };
}

/** Runs {@code request} (it asks the server and reads the answer) while the bar says that the page waits; answers its result. */
export async function whileWaiting(request) {
  const done = startWaiting();
  try {
    return await request();
  } finally {
    done();
  }
}
