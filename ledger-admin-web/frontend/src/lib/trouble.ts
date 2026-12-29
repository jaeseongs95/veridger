// SPDX-License-Identifier: AGPL-3.0-or-later
// What went wrong with a request that got no page for an answer: there is at most one, and the next request takes it away.
import { useSyncExternalStore } from "react";

export interface Trouble {
  /** The message that tells it. */
  key: string;
  /** It was a form that was sent, so its result is not known. */
  write: boolean;
}

let present: Trouble | null = null;
const listeners = new Set<() => void>();

export function tellTrouble(next: Trouble | null): void {
  if (next === present) return;
  present = next;
  listeners.forEach((listener) => listener());
}

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

export const useTrouble = (): Trouble | null => useSyncExternalStore(subscribe, () => present);
