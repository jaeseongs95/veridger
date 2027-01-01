// SPDX-License-Identifier: AGPL-3.0-or-later
// Search and one choice for a list that the server sends whole.
import { type ReactNode, type RefObject, useContext, useState } from "react";
import { SelectPill } from "@/devices/bar-filters";
import { t } from "@/lib/i18n";
import { SearchBox } from "@/records/controls";
import { anyOption, chosenOf } from "@/records/filters";
import { NoMatch } from "@/records/list";
import type { Option } from "@/ui/field";
import { PageRows, useOwnRows } from "@/ui/more";

/** A list of this many rows is narrowed; a shorter one is read whole. */
const MANY = 8;

interface By<T> {
  /** What the search looks in. */
  text: (row: T) => string;
  /** The choice beside the search, such as the state of the row. */
  choice?: { label: string; of: (row: T) => string; options: Option[] };
  /** The rows of one page of the list, when not the usual size. */
  size?: number;
  /** Says what can be typed, where the list has no column of names. */
  find?: string;
  /** The list stands on a page of its own, and takes the rows that the person chose: it is given one page of them, and the pager. */
  whole?: boolean;
}

export function useNarrowed<T>(
  all: T[],
  { text, choice, size, find, whole }: By<T>,
): {
  rows: T[];
  bar: ReactNode;
  /** What an empty list says when the narrowing emptied it. */ none: ReactNode;
  box: RefObject<HTMLDivElement | null>;
  more: ReactNode;
} {
  const usual = useContext(PageRows);
  const [search, setSearch] = useState("");
  const [chosen, setChosen] = useState<string[]>([]);
  const query = search.trim().toLowerCase();
  const rows = all.filter(
    (row) => (!query || text(row).toLowerCase().includes(query)) && (chosen.length === 0 || (!!choice && chosen.includes(choice.of(row)))),
  );
  const pages = useOwnRows(rows);
  const paged = whole ? !!pages.more : rows.length > (size ?? usual) + 2;
  const bar =
    all.length > MANY ? (
      <div className="flex flex-wrap items-center gap-2">
        <SearchBox live label={find ?? t("ui.findByName")} value={search} onSearch={setSearch} className="w-64 max-w-full" />
        {choice && (
          <SelectPill
            atOnce
            filter={{
              type: "select",
              multiple: true,
              name: "shown",
              label: choice.label,
              value: chosen,
              options: [anyOption(), ...choice.options],
            }}
            open={({ shown }) => setChosen(chosenOf(shown as string[]))}
          />
        )}
        {/* a list with pages has its count below it */}
        <output className={paged ? "sr-only" : "text-sm text-muted"}>
          {t("common.rowCount", rows.length)}
        </output>
      </div>
    ) : null;
  const none =
    query || chosen.length > 0 ? (
      <NoMatch
        onReset={() => {
          setSearch("");
          setChosen([]);
        }}
      />
    ) : null;
  return { rows: whole ? pages.shown : rows, bar, none, box: pages.box, more: whole ? pages.more : null };
}
