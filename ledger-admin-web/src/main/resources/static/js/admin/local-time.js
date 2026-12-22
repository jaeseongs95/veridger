// SPDX-License-Identifier: AGPL-3.0-or-later

// Shows every <time datetime="...Z"> (UTC from the server) in the time zone of the browser, and fills the time zone fields of
// the date filters. The server never converts a time zone; without this script the pages show the UTC text.

/** @type {Intl.DateTimeFormatOptions} */
const MEDIUM = { dateStyle: "medium", timeStyle: "medium" };
const format = new Intl.DateTimeFormat(undefined, MEDIUM);
const zone = format.resolvedOptions().timeZone;

/** Shows the times inside {@code root} (the whole page by default) in the time zone of the browser. */
export function formatLocalTimes(root = document) {
  root.querySelectorAll("[data-date-zone]").forEach((field) => {
    if (!field.value && zone) { field.value = zone; }
  });
  root.querySelectorAll("time[datetime]").forEach((time) => {
    const utc = time.getAttribute("datetime");
    const instant = new Date(utc);
    if (!Number.isNaN(instant.getTime())) {
      time.title = utc;
      time.textContent = format.format(instant);
    }
  });
}

/** Formats the page, and the content of an attachment view when it is shown ("veridger:attachment"). */
export function connectLocalTimes(signal) {
  formatLocalTimes();
  document.addEventListener("veridger:attachment", (event) => formatLocalTimes(event.target), { signal });
}
