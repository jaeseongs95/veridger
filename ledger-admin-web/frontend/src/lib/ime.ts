// SPDX-License-Identifier: AGPL-3.0-or-later
// Enter that only ends the letters an input method is composing, such as a Korean syllable, is not a command.
import type { KeyboardEvent as ReactKeyboardEvent } from "react";

/** Safari tells the Enter that ends a composition only by the key code 229, after the composition has ended. */
export function isComposingEnter(event: KeyboardEvent | ReactKeyboardEvent): boolean {
  const key = "nativeEvent" in event ? event.nativeEvent : event;
  return key.key === "Enter" && (key.isComposing || key.keyCode === 229);
}

/** For the `onKeyDown` of a form or of one of its inputs: such an Enter does not send the form. */
export function holdComposingEnter(event: ReactKeyboardEvent): void {
  if (isComposingEnter(event)) event.preventDefault();
}
