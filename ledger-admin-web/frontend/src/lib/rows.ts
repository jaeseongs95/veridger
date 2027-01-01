// SPDX-License-Identifier: AGPL-3.0-or-later
// The rows of one page of a list: what the person chose last, or as many as the window shows without scrolling. A cookie tells
// the server this number, so that the first answer for a list has it: "50" for a chosen one, "fit-25" for one of the window.

/** The page sizes of a list; the server offers the same (`Paging.SIZES`). */
export const ROW_SIZES = [10, 15, 25, 50, 100];

const KEY = "veridger.rows";
/** The cookie that the server reads for a list whose address gives no size (`Paging.ROWS_COOKIE`). */
const COOKIE = "LEDGER_ADMIN_ROWS";
/** The longest that browsers keep a cookie: 400 days, in seconds. */
const COOKIE_SECONDS = 400 * 24 * 60 * 60;
/** The room under the last row for the pager and the margin of the page, in pixels. */
const BELOW = 80;
/** What the storage did not take; it holds as long as the page does. */
let unsaved: number | null = null;

/** The number of rows that the person chose, or null while they have chosen none. */
export function chosenRows(): number | null {
  if (unsaved !== null) return unsaved;
  try {
    const rows = Number(localStorage.getItem(KEY));
    return ROW_SIZES.includes(rows) ? rows : null;
  } catch (failure) {
    console.error("the chosen number of rows could not be read", failure); // the storage is blocked
    return null;
  }
}

export function chooseRows(rows: number): void {
  try {
    localStorage.setItem(KEY, String(rows));
    unsaved = null;
  } catch (failure) {
    console.error("the chosen number of rows could not be kept", failure); // the choice then lasts as long as the page
    unsaved = rows;
  }
  rememberRows(null);
}

/**
 * Tells the server the rows of the next lists: those that the person chose, or else `fitting`, those that the window showed,
 * marked as such, because a list of results takes no more of them than its own.
 * With neither, what the server was told last stays.
 */
export function rememberRows(fitting: number | null): void {
  const rows = chosenRows() ?? (fitting === null ? null : `fit-${fitting}`);
  if (rows === null) return;
  const secure = location.protocol === "https:" ? "; Secure" : "";
  document.cookie = `${COOKIE}=${rows}; Path=/; Max-Age=${COOKIE_SECONDS}; SameSite=Lax${secure}`;
}

/**
 * The largest of `sizes`, up to `most`, whose rows the window shows below the head of `list`; the smallest size when none
 * fits. Null where the list is not laid out, such as in a closed tab: nothing can be told then.
 */
export function fittingRows(list: Element | null | undefined, sizes: number[], most: number): number | null {
  const row = list?.querySelector("tbody tr, :scope > li");
  const box = row?.getBoundingClientRect();
  if (!box?.height) return null;
  const rows = Math.floor((window.innerHeight - box.top - window.scrollY - BELOW) / box.height);
  return sizes.filter((size) => size <= Math.min(rows, most)).at(-1) ?? Math.min(...sizes);
}
