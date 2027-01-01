// SPDX-License-Identifier: AGPL-3.0-or-later
// Enter that only ends the letters an input method is composing, such as a Korean syllable, is not a command.
import type { KeyboardEvent as ReactKeyboardEvent } from "react";

/**
 * How near an Enter must come to the end of a composition to be the key that ended it. Safari sends the composition end
 * before that key and the key without isComposing (WebKit bug 165004), within about 5 ms of each other and at times with the
 * earlier time on the key; the guide of Chrome on an Enter that is safe with an input method takes 50 ms.
 */
const ENDING_KEY_WITHIN_MS = 50;

let compositionEndedAt: number | null = null;
if (typeof document !== "undefined") {
  document.addEventListener("compositionend", (event) => (compositionEndedAt = event.timeStamp), true);
}

/** Whether this Enter is part of a composition: while it lasts, or the key that Safari sends just after it has ended. */
export function isComposingEnter(event: KeyboardEvent | ReactKeyboardEvent): boolean {
  const key = "nativeEvent" in event ? event.nativeEvent : event;
  if (key.key !== "Enter") return false;
  // some input methods and web views tell of a composition by the key code alone
  if (key.isComposing || key.keyCode === 229) return true;
  return compositionEndedAt !== null && Math.abs(key.timeStamp - compositionEndedAt) < ENDING_KEY_WITHIN_MS;
}

/**
 * For the `onKeyDown` of a form or of one of its inputs: such an Enter does not send the form. An input of Base UI, such as
 * the one of a combobox, does not pick from its list with it either.
 */
export function holdComposingEnter(event: ReactKeyboardEvent & { preventBaseUIHandler?: () => void }): void {
  if (!isComposingEnter(event)) return;
  event.preventDefault();
  event.preventBaseUIHandler?.();
}
