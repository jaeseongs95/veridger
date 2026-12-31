// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import type { DateSort } from "@/lib/types";
import { useFileButtons } from "@/records/file-buttons";
import { chosenOf } from "@/records/filters";
import {
  type DatedList,
  datesFilter,
  EmptyList,
  type ListProps,
  MilestoneFact,
  milestoneFilter,
  type MilestoneOptions,
  valueOptions,
} from "@/records/list";
import { cx } from "@/ui/cx";
import { None, TextLink, Time } from "@/ui/text";
import { authorFilter } from "../parts/records/authors";
import { HistoryDialog, historyTarget, HistoryNumber, type HistoryRow, Transition } from "../parts/records/history-dialog";

interface Filters {
  project: string | null;
  entity: string[] | null;
  entityId: string | null;
  op: string[] | null;
  authorId: string[] | null;
  milestone: string | null;
}

interface Props extends ListProps<HistoryRow, Filters>, Omit<DatedList, "updatedSort">, MilestoneOptions {
  createdSort: DateSort;
  defaultPeriod: boolean;
  /** Names of the closed sets as the server writes them; the address takes the entity in lower case. */
  entities: string[];
  ops: string[];
  itemHrefs?: Record<string, string>;
  itemProjects: Record<string, string>;
  itemMilestones: Record<string, string[]>;
  projectNames: Record<string, string>;
  /** The sessions that may have written, for the filter of the author. */
  authors?: string[];
}

export default function HistoryPage() {
  const props = useProps<Props>();
  const { filter, page, paging, itemHrefs = {}, itemProjects, itemMilestones, projectNames } = props;
  const { Page, Filters, Records, Pager, sheet } = useKit();
  const names = useNames();
  const files = useFileButtons<HistoryRow>((row) => `#${row.id}`);
  const [open, setOpen] = useState<HistoryRow | null>(null);
  const project = (row: HistoryRow) => {
    const id = itemProjects[row.id];
    return id ? <TextLink href={href("/history", { project: id })}>{projectNames[id] ?? id}</TextLink> : <None />;
  };
  // the name of a milestone is cut to one line; the record that the cell leads to shows every name
  const milestones = (row: HistoryRow) => {
    const target = historyTarget(row);
    const address = itemHrefs[row.id] ?? recordHref(target.entity, target.id);
    const fact = <MilestoneFact names={itemMilestones[row.id]!} />;
    const width = "max-w-48 @min-[90rem]:max-w-80";
    return address ? (
      <TextLink href={address} className={`inline-flex ${width}`}>
        {fact}
      </TextLink>
    ) : (
      <span title={itemMilestones[row.id]!.join(", ")} className={`flex ${width}`}>
        {fact}
      </span>
    );
  };
  // a column of files says nothing on a page without one
  const attached = page.items.some((row) => row.attachmentId);
  const changed = (row: HistoryRow) => {
    const target = historyTarget(row);
    const address = itemHrefs[row.id] ?? recordHref(target.entity, target.id);
    return (
      <>
        <span>
          {target.deliverable && `${label("entity", row.entity)} · `}
          {label("entity", target.entity)}
        </span>{" "}
        {/* in a span of its own the room of the link to press adds no height to a line */}
        {/* an id that leads nowhere is read here and nowhere else: a long one takes more lines */}
        <span className={cx("font-mono text-[0.92em]", !address && "inline-block w-max max-w-56 break-all whitespace-normal")}>
          {address ? <TextLink href={address}>{target.id}</TextLink> : target.id}
        </span>
      </>
    );
  };
  const about = (row: HistoryRow) => {
    const target = historyTarget(row);
    return `${target.deliverable ? `${label("entity", row.entity)} · ` : ""}${label("entity", target.entity)} ${target.id}`;
  };
  // the history of one record, opened from its page, leads back to it
  const [entity, ...otherEntities] = chosenOf(filter.entity);
  const record =
    entity && otherEntities.length === 0 && filter.entityId && page.items.length > 0 ? recordHref(entity, filter.entityId) : null;
  return (
    <Page title={t("nav.history")} back={record ? { href: record, label: filter.entityId! } : undefined}>
      {/* on a phone the button of the filters takes the whole line */}
      <div className={sheet ? "space-y-2" : "flex flex-wrap items-center gap-x-3 gap-y-2"}>
        <Filters
          path="/history"
          keep={{ project: filter.project }}
          filters={[
            milestoneFilter(props, filter.milestone),
            {
              type: "select",
              name: "entity",
              multiple: true,
              label: t("history.entity"),
              value: filter.entity,
              options: valueOptions(
                "entity",
                props.entities.map((one) => one.toLowerCase()),
              ),
            },
            {
              type: "select",
              name: "op",
              multiple: true,
              label: t("history.op"),
              value: filter.op,
              options: valueOptions("historyOp", props.ops),
            },
            { type: "text", name: "entityId", label: t("history.entityId"), value: filter.entityId },
            authorFilter("authorId", t("history.author"), filter.authorId, props.authors ?? [], names.session),
            // the button says which period is shown while the reader has chosen none
            props.defaultPeriod ? { ...datesFilter(props.dates, true), label: t("history.period.recent") } : datesFilter(props.dates, true),
          ]}
        />
        {sheet && props.defaultPeriod && <p className="text-sm text-muted">{t("history.period.short")}</p>}
      </div>
      <Records
        name="history"
        paged
        label={t("nav.history")}
        rows={page.items}
        rowKey={(row) => row.id}
        onOpen={setOpen}
        columns={[
          { key: "id", header: t("col.no"), cell: (row) => <HistoryNumber row={row} itemHref={itemHrefs[row.id]} /> },
          // where the list is narrow every row has its kind above its id, so the rows keep one height
          {
            key: "target",
            header: t("history.target"),
            essential: true,
            cell: (row) => <span className="inline-flex gap-x-1 whitespace-nowrap @max-[58rem]:flex-col">{changed(row)}</span>,
          },
          {
            key: "op",
            header: t("history.op"),
            essential: true,
            cell: (row) => (
              <span className="inline-flex items-center gap-2 whitespace-nowrap @max-[58rem]:flex-col @max-[58rem]:items-start @max-[58rem]:gap-0">
                <span>{label("historyOp", row.op)}</span>
                <Transition row={row} />
              </span>
            ),
          },
          { key: "reason", header: t("history.reason"), main: true, cell: (row) => row.reason || label("historyOp", row.op) },
          {
            key: "author",
            header: t("history.author"),
            desktopOnly: true,
            cell: (row) => (
              <span className="block w-max max-w-40 whitespace-normal break-words">{names.session(row.authorId, row.id)}</span>
            ),
          },
          { key: "project", header: t("common.project"), hidden: !!filter.project, desktopOnly: true, cell: project },
          {
            key: "milestones",
            largeOnly: true,
            header: t("history.milestone.recorded"),
            desktopOnly: true,
            cell: (row) => (itemMilestones[row.id]?.length ? milestones(row) : <None />),
          },
          {
            key: "created",
            header: t("history.at"),
            sort: props.createdSort,
            essential: true,
            wrap: true,
            cell: (row) => <Time at={row.at} className="text-muted" />,
          },
          { ...files.column, hidden: !attached, largeOnly: true, desktopOnly: true },
        ]}
        actions={sheet ? files.actions : undefined}
        item={(row) => ({
          title: row.reason || label("historyOp", row.op),
          subtitle: `#${row.id} · ${about(row)}`,
          status: (
            <span className="inline-flex flex-wrap items-center gap-2">
              {label("historyOp", row.op)}
              <Transition row={row} />
            </span>
          ),
          facts: [names.session(row.authorId, row.id), <Time key="at" at={row.at} />],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
      <HistoryDialog
        row={open}
        page={open ? itemHrefs[open.id] : undefined}
        milestones={open ? (itemMilestones[open.id] ?? []) : []}
        onClose={() => setOpen(null)}
      />
    </Page>
  );
}
