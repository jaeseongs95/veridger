// SPDX-License-Identifier: AGPL-3.0-or-later
// The order and the widths of the columns a person chose for a list, kept in the storage of the browser for each list.
import { useMemo, useSyncExternalStore } from "react";

// The narrowest head that can still be pressed beside its edge: the widest inset of a head (pl-4), one mark of 16 px such
// as that of the order, and the edge that changes the width (w-6). A person may make a column as wide as they like.
export const MIN_WIDTH = 16 + 16 + 24;
// rounded up: a column that is a part of a pixel too narrow would break its values into lines
export const clampWidth = (width: number) => Math.max(MIN_WIDTH, Math.ceil(width));

interface Layout {
  order: string[];
  widths: Record<string, number>;
  /** The columns that stay also where the list is too narrow for them. */
  kept: string[];
}

export interface Columns extends Layout {
  /** Puts a column at a place of `order`. */
  move: (key: string, toIndex: number) => void;
  /** Sets a width, or gives the column its own back; `measured` fills in the columns that have none yet. */
  resize: (key: string, width: number | null, measured?: Record<string, number>) => void;
  /** Shows a column that the narrow list leaves out, or leaves it out again. */
  keep: (key: string, on: boolean) => void;
  reset: () => void;
  changed: boolean;
}

const storageKey = (name: string) => `veridger.columns.${name}`;
// two tables of one page may show the same list
const listeners = new Set<() => void>();
/** What the storage did not take; it holds as long as the page does. */
const unsaved = new Map<string, string>();

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => void listeners.delete(listener);
}

function stored(name: string): string {
  const kept = unsaved.get(name);
  if (kept !== undefined) return kept;
  try {
    return localStorage.getItem(storageKey(name)) ?? "";
  } catch (failure) {
    console.error("the columns of a list could not be read", failure); // the storage is blocked
    return "";
  }
}

function store(name: string, value: string) {
  try {
    if (value) localStorage.setItem(storageKey(name), value);
    else localStorage.removeItem(storageKey(name));
    unsaved.delete(name);
  } catch (failure) {
    console.error("the columns of a list could not be kept", failure); // the storage is blocked or full
    unsaved.set(name, value);
  }
  for (const listener of listeners) listener();
}

/** The saved layout over the columns there are now; what the storage says is not trusted. */
function parse(raw: string, keys: string[]): Layout {
  const order: string[] = [];
  const widths: Record<string, number> = {};
  const kept: string[] = [];
  for (const piece of raw.split(".")) {
    const [, key, keep, width] = /^([^~+]+)(\+)?(?:~(\d+))?$/.exec(piece) ?? [];
    if (!key || !keys.includes(key) || order.includes(key)) continue;
    order.push(key);
    if (keep) kept.push(key);
    // a number of very many digits reads as no number at all, and that width is not taken
    if (width && Number.isFinite(Number(width))) widths[key] = clampWidth(Number(width));
  }
  // a column that is new since then stands after the one it follows by default
  keys.forEach((key, index) => {
    if (!order.includes(key)) order.splice(index === 0 ? 0 : order.indexOf(keys[index - 1]!) + 1, 0, key);
  });
  return { order, widths, kept };
}

export function useColumns(name: string, keys: string[]): Columns {
  const raw = useSyncExternalStore(subscribe, () => stored(name));
  const list = keys.join(".");
  const layout = useMemo(() => parse(raw, list.split(".")), [raw, list]);
  const usual = layout.order.join(".") === list;

  const save = (changes: Partial<Layout>) => {
    const { order, widths, kept } = { ...layout, ...changes };
    const plain = order.join(".") === list && Object.keys(widths).length === 0 && kept.length === 0;
    store(
      name,
      plain
        ? ""
        : order.map((key) => `${key}${kept.includes(key) ? "+" : ""}${widths[key] === undefined ? "" : `~${widths[key]}`}`).join("."),
    );
  };

  return {
    ...layout,
    changed: !usual || Object.keys(layout.widths).length > 0 || layout.kept.length > 0,
    move(key, toIndex) {
      const order = layout.order.filter((one) => one !== key);
      order.splice(toIndex, 0, key);
      save({ order });
    },
    resize(key, width, measured = {}) {
      const widths = { ...layout.widths };
      for (const [other, size] of Object.entries(measured)) widths[other] ??= clampWidth(size);
      if (width === null) delete widths[key];
      else widths[key] = clampWidth(width);
      save({ widths });
    },
    keep: (key, on) => save({ kept: on ? [...layout.kept, key] : layout.kept.filter((one) => one !== key) }),
    reset: () => store(name, ""),
  };
}
