// SPDX-License-Identifier: AGPL-3.0-or-later
// Whether the page on the screen was answered by the server after it was shown. A page that was kept, or brought back by the browser,
// is old until such an answer is there: nothing is written from it.
import { useSyncExternalStore } from "react";

export type Standing = "current" | "checking" | "failed" | "expired";

export interface PageState {
  standing: Standing;
  /** Goes up when the page must be drawn anew, so that nothing typed or remembered stays from what it showed before. */
  drawn: number;
  signedIn: boolean;
  /** How many writes of this document succeeded. */
  written: number;
}

let present: PageState = { standing: "current", drawn: 0, signedIn: false, written: 0 };
/** Where the focus was when the page became old: its id, an empty text without one, null when nothing had it. */
let focused: string | null = null;
const listeners = new Set<() => void>();

function tell(next: Partial<PageState>): void {
  present = { ...present, ...next };
  listeners.forEach((listener) => listener());
}

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

export const usePageState = (): PageState => useSyncExternalStore(subscribe, () => present);
export const standing = (): Standing => present.standing;
export const isOld = (): boolean => present.standing !== "current";

export function setStanding(next: Standing): void {
  if (next === present.standing) return;
  // read before the inputs are locked, which takes the focus away
  if (present.standing === "current") {
    const active = document.activeElement;
    focused = active && active !== document.body ? active.id : null;
  }
  tell({ standing: next });
}

/** A write succeeded, and the page already shows its answer: the forms read from it what they were filled from. */
export const wrote = (): void => tell({ written: present.written + 1 });

export const drawAnew = (): void => tell({ drawn: present.drawn + 1 });
export const tellSignedIn = (signedIn: boolean): void => void (signedIn === present.signedIn || tell({ signedIn }));

export function resetPageState(signedIn: boolean): void {
  focused = null;
  tell({ standing: "current", drawn: 0, signedIn, written: 0 });
}

/** Once the page is current again: the focus goes back where it was, or to the content, unless the person has put it elsewhere. */
export function takeFocusBack(): void {
  if (present.standing !== "current" || focused === null) return;
  const id = focused;
  focused = null;
  if (document.activeElement && document.activeElement !== document.body) return;
  ((id && document.getElementById(id)) || document.getElementById("main"))?.focus({ preventScroll: true });
}
