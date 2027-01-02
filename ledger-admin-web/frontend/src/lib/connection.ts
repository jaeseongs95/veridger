// SPDX-License-Identifier: AGPL-3.0-or-later
// What the network of the browser is said to be, which decides whether anything is fetched before it is asked for.

interface Connection {
  type?: string;
  saveData?: boolean;
  addEventListener?: (type: "change", listener: () => void) => void;
  removeEventListener?: (type: "change", listener: () => void) => void;
}

const connection = (): Connection | undefined => (navigator as Navigator & { connection?: Connection }).connection;

/**
 * Never where data is to be saved or is paid for (a cellular network). A browser that does not say which network it is on fetches
 * ahead of a pointer and the menu, but not of a touch: a device that is touched is taken to pay unless it says otherwise.
 */
export function mayFetchAhead(touch = false): boolean {
  const { type, saveData } = connection() ?? {};
  if (saveData === true || type === "cellular") return false;
  return !touch || type === "wifi" || type === "ethernet";
}

/** Calls `listener` when the network changes, where the browser tells that; what it returns ends it. */
export function onNetworkChange(listener: () => void): () => void {
  const network = connection();
  network?.addEventListener?.("change", listener);
  return () => network?.removeEventListener?.("change", listener);
}
