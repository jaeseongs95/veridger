// SPDX-License-Identifier: AGPL-3.0-or-later
import { router, usePage } from "@inertiajs/react";
import type { Filter, FiltersProps } from "@/devices/kit";
import { asAsked, askedFor, useAsked } from "@/lib/asked";
import { timeZone } from "@/lib/format";
import { t } from "@/lib/i18n";
import { href, type Query } from "@/lib/links";

/** The chosen values of a filter. A page gives a list, or one text; an empty text is no value. */
export const chosenOf = (value: string | string[] | null | undefined): string[] => [value ?? []].flat().filter(Boolean);

/** The parameters that a filter puts into the address. */
export function parametersOf(filter: Filter): Query {
  switch (filter.type) {
    case "dates":
      return filter.from || filter.to
        ? { dateField: filter.single ? null : (filter.field ?? "created"), dateFrom: filter.from, dateTo: filter.to, dateZone: timeZone() }
        : {};
    case "check":
      return { [filter.name]: filter.value ? "true" : null };
    default:
      return { [filter.name]: filter.type === "select" && filter.multiple ? chosenOf(filter.value) : filter.value };
  }
}

/** The names of the parameters that a filter can put into the address. */
const namesOf = (filter: Filter): string[] => (filter.type === "dates" ? ["dateField", "dateFrom", "dateTo", "dateZone"] : [filter.name]);

/**
 * The filter with what was asked for last under its names, which its fields start from while that answer is not there yet; the
 * filter as it is when nothing is asked for.
 */
export function withAsked(filter: Filter, asked: URLSearchParams | null): Filter {
  if (!asked) return filter;
  switch (filter.type) {
    case "dates":
      return { ...filter, field: asked.get("dateField"), from: asked.get("dateFrom"), to: asked.get("dateTo") };
    case "check":
      return { ...filter, value: asked.get(filter.name) === "true" };
    case "text":
      return { ...filter, value: asked.get(filter.name) };
    case "select": {
      const values = asked.getAll(filter.name);
      // a filter that always has a value gets it from the server when the address does not name one
      if (filter.required && values.length === 0) return filter;
      return { ...filter, value: filter.multiple ? values : (values[0] ?? null) };
    }
  }
}

/** True for a filter that narrows the list now. */
export function isActive(filter: Filter): boolean {
  if (filter.type === "dates") return !!(filter.from || filter.to);
  if (filter.type === "select") return !filter.required && chosenOf(filter.value).length > 0;
  return !!filter.value;
}

/** What an active filter is narrowed to, in words. */
export function valueText(filter: Filter): string {
  if (filter.type === "dates") return `${filter.from ?? ""} ~ ${filter.to ?? ""}`;
  if (filter.type === "check") return "";
  if (filter.type === "select") {
    const [first, ...others] = chosenOf(filter.value);
    // a choice without a value can have a word of its own, such as "all"
    const told = filter.options.find((option) => option.value === (first ?? ""))?.label ?? first ?? "";
    return others.length > 0 ? `${told} ${t("ui.filterMore", others.length)}` : told;
  }
  return filter.value ?? "";
}

/** The number of rows that the address gives: a choice of the person, not a filter, so a link within a list keeps it. */
export function useLimit(): string | null {
  const [path = "", query] = usePage().url.split("?", 2);
  useAsked();
  return (askedFor(path) ?? new URLSearchParams(query)).get("limit");
}

export function useFilters({ path, filters, search, keep, own = {} }: FiltersProps) {
  const all: Filter[] = search ? [{ type: "text", ...search }, ...filters] : filters;
  const limit = useLimit();
  // built on what was asked for last while it is on its way, and on the properties of the page otherwise
  const address = (changed: Query) => {
    const query: Query = { ...keep, ...own, limit };
    for (const filter of all) Object.assign(query, Object.fromEntries(namesOf(filter).map((name) => [name, null])), parametersOf(filter));
    return href(path, { ...asAsked(path, query), ...changed });
  };
  const open = (changed: Query) => {
    const next = address(changed);
    // such as an "apply" without a change or a search for the same words
    if (next !== address({})) router.get(next, {}, { preserveState: true, preserveScroll: true });
  };
  const cleared = () => {
    const none: Query = Object.fromEntries(Object.keys(own).map((name) => [name, null]));
    for (const filter of all) {
      if (!(filter.type === "select" && filter.required)) for (const name of namesOf(filter)) none[name] = null;
    }
    return none;
  };
  return {
    /** Shows the list with these parameters changed, from its first page. */
    open,
    /** The same as a link: what is not named stays as it is. */
    hrefWith: address,
    active: filters.filter(isActive),
    /** Whether anything narrows the list, the search too. */
    narrowed: all.some(isActive) || Object.values(own).some((value) => chosenOf(value).length > 0),
    reset: () => open(cleared()),
    /** The same as a link, for a list that the filters emptied. */
    resetHref: address(cleared()),
  };
}

export const anyOption = () => ({ value: "", label: t("common.any") });
