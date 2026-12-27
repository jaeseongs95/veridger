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
      // a fatal decoder refuses bytes that are not UTF-8 with a TypeError: the box keeps its text and says why
      if (notUtf8 instanceof TypeError) { read = null; } else { throw notUtf8; }
    }
    input.value = "";
    if (read === null) { refuse(input, error, error.dataset.notUtf8); return; }
    // a text box holds and counts a line break as one LF, whatever the file wrote
    read = read.replace(/\r\n?/g, "\n");
    if (text.maxLength >= 0 && read.length > text.maxLength) { refuse(input, error, error.dataset.tooLong); return; }
    text.value = read;
    text.dispatchEvent(new Event("input", { bubbles: true }));
    text.focus();
  }, { signal });
}

/** Shows why the file was not taken and puts the focus back on the field, which the sentence describes. */
function refuse(input, error, message) {
  tell(error, message);
  input.focus();
}

function tell(error, message) {
  error.textContent = message;
  error.hidden = message === "";
}
