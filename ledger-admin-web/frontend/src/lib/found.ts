// SPDX-License-Identifier: AGPL-3.0-or-later
// Where this browser keeps the records that the finder found last.

export const FOUND_KEY = "veridger.found";

/** Forgets them: their titles are not for whoever uses the browser after the person signed out. */
export function forgetFound(): void {
  try {
    localStorage.removeItem(FOUND_KEY);
  } catch (failure) {
    console.error("the records found before could not be removed", failure); // the storage is blocked
  }
}
