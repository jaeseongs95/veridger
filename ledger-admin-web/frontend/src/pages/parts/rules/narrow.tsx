// SPDX-License-Identifier: AGPL-3.0-or-later
// The search and the one choice that narrow a list of rules, sets, proposals or records; the lists are whole in the browser.
import { useState } from "react";
import { SelectPill } from "@/devices/bar-filters";
import { t } from "@/lib/i18n";
import { SearchBox } from "@/records/controls";
import { chosenOf } from "@/records/filters";
import { NoMatch } from "@/records/list";
import type { Option } from "@/ui/field";

/** A list this short is read faster than it is searched. */
const FEW = 10;

export function useNarrow<T>(rows: T[], text: (row: T) => string, choice?: { label: string; options: Option[]; of: (row: T) => string }, searched = t("rules.search")) {
  const [query, setQuery] = useState("");
  const [chosen, setChosen] = useState<string[]>([]);
  const needle = query.trim().toLowerCase();
  const narrowed = needle !== "" || chosen.length > 0;
  const shown = rows.filter((row) => (needle === "" || text(row).toLowerCase().includes(needle)) && (chosen.length === 0 || (!!choice && chosen.includes(choice.of(row)))));
  const search = rows.length <= FEW ? null : <SearchBox label={searched} value={query} onSearch={setQuery} live className="w-64 max-sm:w-auto max-sm:min-w-40 max-sm:flex-1" />;
  const bar =
    search && (
      <div className="flex flex-wrap items-center gap-2">
        {search}
        {choice && <SelectPill atOnce filter={{ type: "select", multiple: true, name: "shown", label: choice.label, value: chosen, options: [{ value: "", label: t("rules.search.all") }, ...choice.options] }} open={({ shown }) => setChosen(chosenOf(shown as string[]))} />}
      </div>
    );
  /** `key` starts a list at its first page again when what it shows changes. */
  const reset = () => {
    setQuery("");
    setChosen([]);
  };
  return { shown, search, bar, narrowed, key: `${chosen.join()}/${needle}`, none: narrowed ? <NoMatch onReset={reset} /> : null };
}
