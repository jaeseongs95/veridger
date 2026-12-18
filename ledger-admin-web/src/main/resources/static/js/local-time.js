// Shows every <time datetime="...Z"> (UTC from the server) in the time zone of the browser.
// The server never converts a time zone; without this script the pages show the UTC text.
(function () {
  "use strict";
  const format = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "medium" });
  const zone = format.resolvedOptions().timeZone;
  function localizeDates(event) {
    const root = event && event.nodeType === 1 ? event
      : event && event.type === "veridger:attachment" ? event.target : document;
    root.querySelectorAll("[data-date-zone]").forEach(function (field) {
      if (!field.value && zone) { field.value = zone; }
    });
    root.querySelectorAll("time[datetime]").forEach(function (time) {
      const utc = time.getAttribute("datetime");
      const instant = new Date(utc);
      if (!isNaN(instant.getTime())) {
        time.title = utc;
        time.textContent = format.format(instant);
      }
    });
  }

  window.veridgerFormatLocalTimes = localizeDates;
  localizeDates();
  document.addEventListener("veridger:page", localizeDates);
  document.addEventListener("veridger:attachment", localizeDates);
})();
