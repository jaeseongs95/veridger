// SPDX-License-Identifier: AGPL-3.0-or-later
// What the person asked for last while its answer is not there yet: the next address is built on it, so that a second choice
// does not drop the first one, whose request the second one cancels.
import { router } from "@inertiajs/react";
import { useSyncExternalStore } from "react";
import type { Query } from "./links";

/** The visit that takes the place of the page and has not ended. */
let underWay: { id: string; method: string; url: URL } | null = null;
const listeners = new Set<() => void>();

function tell(next: typeof underWay): void {
  underWay = next;
  listeners.forEach((listener) => listener());
}

// a visit that was refused never starts, and one that was cancelled or failed finishes as well as an answered one
router.on("start", ({ detail: { visit } }) => {
  if (!visit.async && !visit.prefetch) tell({ id: visit.id, method: visit.method, url: visit.url });
});
router.on("finish", ({ detail: { visit } }) => {
  if (underWay?.id === visit.id) tell(null);
});

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

/** Draws the component again when what is asked for changes, so that its links follow. */
export const useAsked = () => useSyncExternalStore(subscribe, () => underWay);

export const visitUnderWay = (): boolean => underWay !== null;

/** The parameters of the page at `path` that is asked for now; null when none is. */
export const askedFor = (path: string): URLSearchParams | null =>
  underWay?.method === "get" && underWay.url.pathname === path ? underWay.url.searchParams : null;

/** `query` with the values that were asked for last under its names; as it is when nothing is asked for. */
export function asAsked(path: string, query: Query): Query {
  const asked = askedFor(path);
  return asked ? Object.fromEntries(Object.keys(query).map((name) => [name, asked.getAll(name)])) : query;
}

/** The parameters that say which page of a list is shown. */
const PLACE = ["cursor", "back", "ccursor", "cback", "auditAfter"];

function withoutPlace(parameters: URLSearchParams): URLSearchParams {
  const rest = new URLSearchParams(parameters);
  for (const name of PLACE) rest.delete(name);
  rest.sort();
  return rest;
}

const parted = (address: string): [path: string, parameters: URLSearchParams] => {
  const [path = "", query] = address.split("?", 2);
  return [path, new URLSearchParams(query)];
};

/** A link of the server that sorts a list, with the filters that were asked for last. */
export function sortAsAsked(address: string): string {
  const [path, link] = parted(address);
  const asked = askedFor(path);
  if (!asked) return address;
  const next = withoutPlace(asked);
  for (const name of ["sort", "direction"]) next.set(name, link.get(name) ?? "");
  return `${path}?${next}`;
}

/**
 * A link of the server to another page of the list at `shown`. While the list is asked for with other filters, its pages are not
 * known, so the link leads to the first one.
 */
export function stepAsAsked(address: string, shown: string): string {
  const [path, link] = parted(address);
  const asked = askedFor(path);
  if (!asked) return address;
  const next = withoutPlace(asked).toString();
  const same = [link, parted(shown)[1]].some((one) => withoutPlace(one).toString() === next);
  return same ? address : `${path}?${next}`;
}

/** Whether two lists of chosen values ask for the same: neither their order nor a value given twice matters. */
export const sameChoices = (one: string[], other: string[]): boolean => one.every((value) => other.includes(value)) && other.every((value) => one.includes(value));
