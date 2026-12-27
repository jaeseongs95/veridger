// SPDX-License-Identifier: AGPL-3.0-or-later

// The form of the review guidelines ([data-guidelines-file]): the owner can take the text of a file into the box. The file is read
// here as UTF-8 that must decode without an error, and nothing is sent before the owner saves the form. Without the script the file
// field stays hidden, and the owner pastes the text.

/** Connects the file field to the text box that its data-guidelines-file names. */
export function connectGuidelinesFile(field, signal) {
  const input = field.querySelector('input[type="file"]');
  const error = field.querySelector("[data-file-error]");
  const text = document.getElementById(field.dataset.guidelinesFile);
  if (!input || !error || !text) { return; }
  field.hidden = false;
  input.addEventListener("change", async () => {
    tell(error, "");
    const file = input.files?.[0];
    if (!file) { return; }
    let read = null;
    try {
      read = new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer());
    } catch (notUtf8) {
      console.debug("the chosen file is not UTF-8", notUtf8);
    }
    input.value = "";
    if (read === null) { tell(error, error.dataset.notUtf8); return; }
    if (text.maxLength >= 0 && read.length > text.maxLength) { tell(error, error.dataset.tooLong); return; }
    text.value = read;
    text.dispatchEvent(new Event("input", { bubbles: true }));
    text.focus();
  }, { signal });
}

function tell(error, message) {
  error.textContent = message;
  error.hidden = message === "";
}
