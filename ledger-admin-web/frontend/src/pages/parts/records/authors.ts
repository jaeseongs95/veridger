// SPDX-License-Identifier: AGPL-3.0-or-later
import type { Filter } from "@/devices/kit";
import { shortId } from "@/lib/labels";
import { anyOption, chosenOf } from "@/records/filters";

/**
 * Who wrote, chosen by name: nobody knows the id of a session by heart. Sessions that have the same name are told apart by their
 * ids, a generated one by its start. The address may name another author; it stays visible, because it narrows the list.
 */
export function authorFilter(
  name: string,
  label: string,
  value: string[] | null,
  authors: string[],
  nameOf: (author: string) => string,
): Filter {
  const all = [...authors, ...chosenOf(value).filter((author) => !authors.includes(author))];
  const named = all.map((author) => ({ value: author, label: nameOf(author) }));
  const options = named
    .map((one) =>
      named.filter((other) => other.label === one.label).length > 1
        ? { ...one, label: `${one.label} (${shortId(one.value.slice(one.value.indexOf(":") + 1))})` }
        : one,
    )
    .toSorted((a, b) => a.label.localeCompare(b.label));
  return { type: "select", multiple: true, name, label, value, options: [anyOption(), ...options] };
}
