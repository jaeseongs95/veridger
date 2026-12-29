// SPDX-License-Identifier: AGPL-3.0-or-later
// The search and the one choice that narrow a list of rules, sets, proposals or records; the lists are whole in the browser.
import { useState } from "react";
import { t } from "@/lib/i18n";
import { SearchBox } from "@/records/controls";
import { type Option, Select } from "@/ui/field";
import { Empty } from "@/ui/layout";

/** A list this short is read faster than it is searched. */
const FEW = 10;

export function useNarrow<T>(rows: T[], text: (row: T) => string, choice?: { label: string; options: Option[]; of: (row: T) => string }, searched = t("rules.search")) {
  const [query, setQuery] = useState("");
  const [chosen, setChosen] = useState("");
  const needle = query.trim().toLowerCase();
  const narrowed = needle !== "" || chosen !== "";
  const shown = rows.filter((row) => (needle === "" || text(row).toLowerCase().includes(needle)) && (chosen === "" || choice?.of(row) === chosen));
  const search = rows.length <= FEW ? null : <SearchBox label={searched} value={query} onSearch={setQuery} live className="w-64 max-sm:w-auto max-sm:min-w-40 max-sm:flex-1" />;
  const bar =
    search && (
      <div className="flex flex-wrap items-center gap-2">
        {search}
        {choice && <Select aria-label={choice.label} className="w-auto" value={chosen} onChange={(event) => setChosen(event.target.value)} options={[{ value: "", label: `${choice.label}: ${t("rules.search.all")}` }, ...choice.options]} />}
      </div>
    );
  /** `key` starts a list at its first page again when what it shows changes. */
  return { shown, search, bar, narrowed, key: `${chosen}/${needle}`, none: narrowed ? <Empty title={t("common.noMatch")} /> : null };
}
