// SPDX-License-Identifier: AGPL-3.0-or-later
import { router, usePage } from "@inertiajs/react";
import type { Filter, FiltersProps } from "@/devices/kit";
import { timeZone } from "@/lib/format";
import { t } from "@/lib/i18n";
import { href, type Query } from "@/lib/links";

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
      return { [filter.name]: filter.value };
  }
}

/** True for a filter that narrows the list now. */
export function isActive(filter: Filter): boolean {
  if (filter.type === "dates") return !!(filter.from || filter.to);
  if (filter.type === "select" && filter.required) return false;
  return !!filter.value;
}

/** What an active filter is narrowed to, in words. */
export function valueText(filter: Filter): string {
  if (filter.type === "dates") return `${filter.from ?? ""} ~ ${filter.to ?? ""}`;
  if (filter.type === "check") return "";
  if (filter.type === "select") return filter.options.find((option) => option.value === filter.value)?.label ?? filter.value ?? "";
  return filter.value ?? "";
}

export function useFilters({ path, filters, search, keep }: FiltersProps) {
  const all: Filter[] = search ? [{ type: "text", ...search }, ...filters] : filters;
  const { url } = usePage();
  const open = (changed: Query) => {
    // the number of rows is a choice of the person, not a filter
    const query: Query = { ...keep, limit: new URLSearchParams(url.split("?", 2)[1]).get("limit") };
    for (const filter of all) Object.assign(query, parametersOf(filter));
    router.get(href(path, { ...query, ...changed }), {}, { preserveState: true, preserveScroll: true });
  };
  const cleared = () => {
    const none: Query = {};
    for (const filter of all) {
      if (filter.type === "dates") Object.assign(none, { dateField: null, dateFrom: null, dateTo: null, dateZone: null });
      else if (!(filter.type === "select" && filter.required)) none[filter.name] = null;
    }
    return none;
  };
  return {
    /** Shows the list with these parameters changed, from its first page. */
    open,
    active: filters.filter(isActive),
    /** Whether anything narrows the list, the search too. */
    narrowed: all.some(isActive),
    reset: () => open(cleared()),
  };
}

export const anyOption = () => ({ value: "", label: t("common.any") });
