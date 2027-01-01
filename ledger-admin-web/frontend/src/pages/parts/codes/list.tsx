// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { SelectPill } from "@/devices/bar-filters";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import { SearchBox } from "@/records/controls";
import { anyOption, chosenOf } from "@/records/filters";
import { Button } from "@/ui/button";
import { Empty } from "@/ui/layout";
import { useOwnRows } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";
import { codeKey, type CodesProps, type CommonCode, RELATION_KIND } from "./types";

interface Props {
  /** The group on the screen; null shows the codes of every group. */
  group: string | null;
  edit: (code: CommonCode) => void;
  changeState: (code: CommonCode) => void;
}

/** The codes of a group, searched and narrowed by state in the browser. */
export function CodeList({ group, edit, changeState }: Props) {
  const { codes, states, attributeSlots, operationalGroups, codeAffectedProjects } = useProps<CodesProps>();
  const { Records } = useKit();
  const [search, setSearch] = useState("");
  const [state, setState] = useState<string[]>([]);

  const query = search.trim().toLowerCase();
  const inGroup = codes.filter((code) => !group || code.group === group);
  const rows = inGroup.filter(
    (code) =>
      (state.length === 0 || state.includes(code.state)) &&
      (!query ||
        [code.group, label("codeGroup", code.group), code.code, code.nameKo, code.nameEn ?? ""].join(" ").toLowerCase().includes(query)),
  );

  const { box, shown, more } = useOwnRows(rows);
  const attributes = (code: CommonCode) =>
    attributeSlots
      .filter((slot) => code.attributes[slot.column] !== undefined)
      .map((slot) => {
        const meaning = slot.byGroup[code.group];
        const value = code.attributes[slot.column] ?? "";
        const shown =
          meaning?.format === "FLAG" && (value === "Y" || value === "N") ? t(value === "Y" ? "common.yes" : "common.no") : value;
        return `${meaning ? localName(meaning.nameKo, meaning.nameEn) : t("codes.attributes.other", attributeSlots.indexOf(slot) + 1)}: ${shown}`;
      })
      .concat(operationalGroups.includes(code.group) ? [t("codes.affectedProjects", codeAffectedProjects[codeKey(code)] ?? 0)] : [])
      .join(" · ");
  const status = (code: CommonCode) => (
    <Status tone={code.state === "ACTIVE" ? "good" : "neutral"}>{label("codeState", code.state)}</Status>
  );
  const direction = (code: CommonCode) => (code.group === RELATION_KIND ? label("codeDirection", code.direction) : "");

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        <SearchBox live label={t("codes.search.label")} value={search} onSearch={setSearch} className="w-64 max-w-full" />
        <SelectPill
          atOnce
          filter={{
            type: "select",
            multiple: true,
            name: "shown",
            label: t("common.state"),
            value: state,
            options: [anyOption(), ...states.map((one) => ({ value: one, label: label("codeState", one) }))],
            required: state.length === 0,
          }}
          open={({ shown }) => setState(chosenOf(shown as string[]))}
        />
        {/* a list with pages has its count below it */}
        <output className={more ? "sr-only" : "text-sm text-muted"}>
          {t("common.rowCount", rows.length)}
        </output>
      </div>
      <div ref={box} className="space-y-3">
        <Records
          name="codes"
          paged
          label={group ? label("codeGroup", group) : t("codes.title")}
          rows={shown}
          rowKey={codeKey}
          columns={[
            {
              key: "name",
              header: t("codes.nameKo"),
              main: true,
              // what a relation says in each direction tells the relations apart: it stands under the name, where no narrow list drops it
              cell: (code) =>
                direction(code) ? (
                  <>
                    <span className="block whitespace-normal break-words">{code.nameKo}</span>
                    <span className="block text-xs font-normal whitespace-normal text-muted">{direction(code)}</span>
                  </>
                ) : (
                  code.nameKo
                ),
            },
            { key: "group", header: t("codes.group"), hidden: !!group, cell: (code) => label("codeGroup", code.group) },
            // an identifier is read whole: the column takes the width of the longest one
            { key: "code", header: t("codes.code"), cell: (code) => <Code className="whitespace-nowrap">{code.code}</Code> },
            { key: "state", header: t("common.state"), essential: true, cell: status },
            {
              key: "nameEn",
              header: t("codes.nameEn"),
              desktopOnly: true,
              cell: (code) =>
                code.nameEn ? <span className="block w-max max-w-40 whitespace-normal break-words">{code.nameEn}</span> : <None />,
            },
            {
              key: "attributes",
              header: t("codes.attributes"),
              desktopOnly: true,
              largeOnly: true,
              cell: (code) =>
                attributes(code) ? (
                  <span className="block w-max max-w-80 whitespace-normal break-words">{attributes(code)}</span>
                ) : (
                  <None />
                ),
            },
            { key: "sort", header: t("codes.sort"), desktopOnly: true, largeOnly: true, align: "end", cell: (code) => code.sortOrder },
          ]}
          item={(code) => ({
            title: <span className="line-clamp-1">{localName(code.nameKo, code.nameEn, code.code)}</span>,
            subtitle: code.code,
            status: status(code),
            facts: [
              <span key="about" className="block break-words">
                {[group ? "" : label("codeGroup", code.group), direction(code), attributes(code)].filter(Boolean).join(" · ")}
              </span>,
            ],
          })}
          actions={(code) => [
            { label: t("codes.edit"), onSelect: () => edit(code) },
            {
              label: t(code.state === "ACTIVE" ? "codes.deactivate" : "codes.reactivate"),
              danger: code.state === "ACTIVE",
              onSelect: () => changeState(code),
            },
          ]}
          empty={
            <Empty
              title={t(inGroup.length ? "common.noMatch" : "common.noRows")}
              action={
                inGroup.length > 0 && (
                  <Button
                    onClick={() => {
                      setSearch("");
                      setState([]);
                    }}
                  >
                    {t("common.resetFilters")}
                  </Button>
                )
              }
            />
          }
        />
        {more}
      </div>
    </div>
  );
}
