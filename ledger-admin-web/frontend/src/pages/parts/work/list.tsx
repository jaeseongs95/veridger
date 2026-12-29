// SPDX-License-Identifier: AGPL-3.0-or-later
// The list of specifications and the list of tasks: the same records with another name of the state.
import { type Column, type Filter, useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import {
  createdColumn, type DatedList, datesFilter, EmptyList, idColumn, latestMilestone, type ListProps, milestoneColumn, milestoneFilter, type MilestoneOptions, updatedColumn, valueOptions,
} from "@/records/list";
import { Who } from "@/records/item/sections";
import { Status } from "@/ui/status";
import { Time } from "@/ui/text";

export interface WorkRow {
  id: string;
  title: string;
  ownerActorId: string | null;
  createdAt: string;
  updatedAt: string;
  milestones: string[];
}

export interface WorkFilters {
  q: string | null;
  attention: string | null;
  owner: string | null;
  milestone: string | null;
}

export type WorkListProps<T, F> = ListProps<T, F> & DatedList & MilestoneOptions & { attentions: string[] };

interface Props<T> {
  entity: "spec" | "task";
  path: string;
  title: string;
  /** The parameter of the state filter, its name, the values it offers and the value it has now. */
  state: { name: string; label: string; values: string[]; value: string | null; of: (row: T) => string };
  /** Filters and columns that only one of the lists has. */
  filters?: Filter[];
  columns?: Column<T>[];
  facts?: (row: T) => string | null;
}

export function WorkList<T extends WorkRow, F extends WorkFilters>({ entity, path, title, state, filters = [], columns = [], facts }: Props<T>) {
  const props = useProps<WorkListProps<T, F>>();
  const { choice, filter, page, paging } = props;
  const { Filters, Records, Pager } = useKit();
  const kind = entity === "spec" ? "specStatus" : "taskState";
  const status = (row: T) => <Status state={state.of(row)}>{label(kind, state.of(row))}</Status>;
  return (
    <>
      <Filters
        path={path}
        keep={{ project: choice.selected }}
        search={{ name: "q", label: t("ui.findInList"), value: filter.q }}
        filters={[
          { type: "select", name: state.name, label: state.label, value: state.value, options: valueOptions(kind, state.values) },
          milestoneFilter(props, filter.milestone),
          { more: true, type: "select", name: "attention", label: t("common.attention"), value: filter.attention, options: valueOptions("attention", props.attentions) },
          datesFilter(props.dates),
          ...filters.map((one) => ({ ...one, more: true })),
          { more: true, type: "text", name: "owner", label: t("common.owner"), value: filter.owner },
        ]}
      />
      <Records
        name={`${entity}s`}
        paged
        label={title}
        rows={page.items}
        rowKey={(row) => row.id}
        href={(row) => recordHref(entity, row.id)}
        columns={[
          idColumn(),
          { key: "title", header: t("col.title"), main: true, cell: (row) => row.title },
          { key: "status", header: state.label, cell: status },
          ...columns,
          milestoneColumn(),
          { key: "owner", header: t("common.owner"), desktopOnly: true, cell: (row) => <Who id={row.ownerActorId} className="max-w-40" /> },
          updatedColumn(props.updatedSort),
          createdColumn(props.createdSort),
        ]}
        item={(row) => ({
          title: row.title,
          subtitle: row.id,
          status: status(row),
          facts: [facts?.(row), latestMilestone(row.milestones), <Time key="updated" at={row.updatedAt} />],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
    </>
  );
}
