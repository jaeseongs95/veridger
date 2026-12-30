// SPDX-License-Identifier: AGPL-3.0-or-later
// A list that one of its rows takes the place of, in the same popup, and the way back to it.
import { type FocusEvent, useRef } from "react";
import { flushSync } from "react-dom";

/**
 * Gives the focus back to where it was in the list when the list comes back: without it the keyboard would start again at the top
 * of the popup. The box of the list takes `onFocus`; `back` shows the list again.
 */
export function useStepBack() {
  const last = useRef<HTMLElement | null>(null);
  return {
    onFocus: (event: FocusEvent<HTMLElement>) => {
      // a menu of a row is drawn outside the box: what opened it is the place to go back to
      if (event.currentTarget.contains(event.target)) last.current = event.target as HTMLElement;
    },
    back: (show: () => void) => {
      flushSync(show);
      last.current?.focus();
    },
  };
}
