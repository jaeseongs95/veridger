// SPDX-License-Identifier: AGPL-3.0-or-later
// The list of specifications and the list of tasks: the same records with another name of the state.
import { type Column, type Filter, useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import {
  createdColumn, type DatedList, datesFilter, EmptyList, idColumn, type ListProps, milestoneColumn, milestoneFilter, MilestoneFact, type MilestoneOptions, useOwnerFilter, SortMenu, TimeFact, updatedColumn,
  valueOptions,
} from "@/records/list";
import { Who } from "@/records/item/references";
import { Status } from "@/ui/status";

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
  attention: string[] | null;
  owner: string[] | null;
  milestone: string | null;
}

export type WorkListProps<T, F> = ListProps<T, F> & DatedList & MilestoneOptions & { attentions: string[] };

interface Props<T> {
  entity: "spec" | "task";
  path: string;
  title: string;
  /** The parameter of the state filter, its name, the values it offers and the value it has now. */
  state: { name: string; label: string; values: string[]; value: string[] | null; of: (row: T) => string };
  /** Filters and columns that only one of the lists has. */
  filters?: Filter[];
  columns?: Column<T>[];
  facts?: (row: T) => string | null;
}

export function WorkList<T extends WorkRow, F extends WorkFilters>({ entity, path, title, state, filters = [], columns = [], facts }: Props<T>) {
  const props = useProps<WorkListProps<T, F>>();
  const { choice, filter, page, paging } = props;
  const { Filters, Records, Pager } = useKit();
  const names = useNames();
  const owner = useOwnerFilter(filter.owner, names.session);
  const kind = entity === "spec" ? "specStatus" : "taskState";
  const status = (row: T) => <Status state={state.of(row)}>{label(kind, state.of(row))}</Status>;
  // a row of a phone tells the date that the list is sorted by, or the order could not be read from the rows
  const time = (row: T) =>
    props.createdSort?.ariaSort ? <TimeFact key="created" name={t("col.createdShort")} at={row.createdAt} /> : <TimeFact key="updated" name={t("col.updatedShort")} at={row.updatedAt} />;
  return (
    <>
      <Filters
        path={path}
        keep={{ project: choice.selected }}
        search={{ name: "q", label: t("ui.findInList"), value: filter.q }}
        filters={[
          { type: "select", multiple: true, name: state.name, label: state.label, value: state.value, options: valueOptions(kind, state.values) },
          milestoneFilter(props, filter.milestone),
          { more: true, type: "select", name: "attention", multiple: true, label: t("common.attention"), value: filter.attention, options: valueOptions("attention", props.attentions) },
          datesFilter(props.dates),
          ...filters.map((one) => ({ ...one, more: true })),
          owner,
        ]}
      >
        {/* the short names, so that the button of a phone tells the whole order */}
        <SortMenu sorts={[{ name: t("col.createdShort"), sort: props.createdSort }, { name: t("col.updatedShort"), sort: props.updatedSort }]} />
      </Filters>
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
          { key: "status", header: state.label, essential: true, cell: status },
          ...columns,
          milestoneColumn(),
          { key: "owner", header: t("common.owner"), desktopOnly: true, largeOnly: true, cell: (row) => <Who id={row.ownerActorId} className="max-w-40" /> },
          updatedColumn(props.updatedSort),
          createdColumn(props.createdSort),
        ]}
        item={(row) => ({
          title: row.title,
          subtitle: row.id,
          status: status(row),
          facts: [facts?.(row), row.milestones.length > 0 && <MilestoneFact key="milestone" names={row.milestones} />, time(row)],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
    </>
  );
}
