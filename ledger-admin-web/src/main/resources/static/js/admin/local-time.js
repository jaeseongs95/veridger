// SPDX-License-Identifier: AGPL-3.0-or-later

// Shows every <time datetime="...Z"> (UTC from the server) in the time zone of the browser, and fills the time zone fields of
// the date filters. The server never converts a time zone; without this script the pages show the UTC text.

/** @type {Intl.DateTimeFormatOptions} */
const MEDIUM = { dateStyle: "medium", timeStyle: "medium" };
const format = new Intl.DateTimeFormat(undefined, MEDIUM);
/** @type {Intl.DateTimeFormatOptions} */
const TIME = { timeStyle: "medium" };
const timeOfDay = new Intl.DateTimeFormat(undefined, TIME);
const zone = format.resolvedOptions().timeZone;

/**
 * {@code instant} as a date and a time of day that each stay on one line, so that a narrow cell breaks only between them. The
 * text is what the browser writes for the whole; where its language does not write the time last, it stays one text.
 */
function partsOf(instant) {
  const text = format.format(instant);
  const time = timeOfDay.format(instant);
  if (!text.endsWith(time)) { return [text]; }
  const date = text.slice(0, -time.length);
  return [date.trimEnd(), time].flatMap((part, i) => {
    const span = document.createElement("span");
    span.className = "time-part";
    span.textContent = part;
    return i === 0 ? [span, " "] : [span];
  });
}

/** Shows the times inside {@code root} (the whole page by default) in the time zone of the browser. */
export function formatLocalTimes(root = document) {
  root.querySelectorAll("[data-date-zone]").forEach((field) => {
    if (!field.value && zone) { field.value = zone; }
  });
  root.querySelectorAll("time[datetime]").forEach((time) => {
    const utc = time.getAttribute("datetime");
    if (time.title === utc) { return; }
    const instant = new Date(utc);
    if (!Number.isNaN(instant.getTime())) {
      time.title = utc;
      time.replaceChildren(...partsOf(instant));
    }
  });
}

/** Formats the page, and the content of an attachment view when it is shown ("veridger:attachment"). */
export function connectLocalTimes(signal) {
  formatLocalTimes();
  document.addEventListener("veridger:attachment", (event) => formatLocalTimes(event.target), { signal });
}
