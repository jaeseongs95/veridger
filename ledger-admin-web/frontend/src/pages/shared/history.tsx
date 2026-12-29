// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { DateSort } from "@/lib/types";
import { type DatedList, datesFilter, EmptyList, type ListProps, milestoneFilter, type MilestoneOptions, valueOptions } from "@/records/list";
import { None, TextLink, Time } from "@/ui/text";
import { attachmentActions } from "../parts/records/attachment";
import { changeCount, HistoryDialog, historyTarget, HistoryTarget, type HistoryRow, Transition } from "../parts/records/history-dialog";
import { Opener } from "../parts/records/opener";

interface Filters {
  project: string | null;
  entity: string | null;
  entityId: string | null;
  op: string | null;
  authorId: string | null;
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
}

export default function HistoryPage() {
  const props = useProps<Props>();
  const { filter, page, paging, itemHrefs = {}, itemProjects, itemMilestones, projectNames } = props;
  const { Page, Filters, Records, Pager, device } = useKit();
  const tablet = device === "tablet";
  const names = useNames();
  const [open, setOpen] = useState<HistoryRow | null>(null);
  const project = (row: HistoryRow) => {
    const id = itemProjects[row.id];
    return id ? <TextLink href={href("/history", { project: id })}>{projectNames[id] ?? id}</TextLink> : <None />;
  };
  const opener = (row: HistoryRow, text: string) => <Opener text={text} onOpen={() => setOpen(row)} />;
  const about = (row: HistoryRow) => {
    const target = historyTarget(row);
    return `${target.deliverable ? `${label("entity", row.entity)} · ` : ""}${label("entity", target.entity)} ${target.id}`;
  };
  return (
    <Page title={t("nav.history")}>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <Filters
          path="/history"
          keep={{ project: filter.project }}
          filters={[
            milestoneFilter(props, filter.milestone),
            { type: "select", name: "entity", label: t("history.entity"), value: filter.entity, options: valueOptions("entity", props.entities.map((one) => one.toLowerCase())) },
            { type: "select", name: "op", label: t("history.op"), value: filter.op, options: valueOptions("historyOp", props.ops) },
            { type: "text", name: "entityId", label: t("history.entityId"), value: filter.entityId },
            { type: "text", name: "authorId", label: t("history.author"), value: filter.authorId },
            // last, so that the note about the period stands beside it
            datesFilter(props.dates, true),
          ]}
        />
        {props.defaultPeriod && <p className="text-sm text-muted">{t("history.period.short")}</p>}
      </div>
      <Records
        label={t("nav.history")}
        rows={page.items}
        rowKey={(row) => row.id}
        columns={[
          { key: "id", header: t("col.no"), cell: (row) => <span className="font-mono text-muted">#{row.id}</span> },
          { key: "target", header: t("history.target"), cell: (row) => <HistoryTarget row={row} itemHref={itemHrefs[row.id]} /> },
          {
            key: "op",
            header: t("history.op"),
            cell: (row) => (
              <span className="inline-flex items-center gap-2 whitespace-nowrap">
                <span className={tablet && row.op === "TRANSITION" && row.toState ? "portrait:sr-only" : undefined}>{label("historyOp", row.op)}</span>
                <Transition row={row} short={tablet} />
              </span>
            ),
          },
          { key: "reason", header: t("history.reason"), main: true, cell: (row) => opener(row, row.reason || label("historyOp", row.op)) },
          { key: "author", header: t("history.author"), desktopOnly: true, cell: (row) => <span className="block max-w-40 truncate">{names.session(row.authorId, row.id)}</span> },
          { key: "project", header: t("common.project"), hidden: !!filter.project, desktopOnly: true, cell: project },
          {
            key: "milestones",
            header: t("history.milestone.recorded"),
            desktopOnly: true,
            cell: (row) => (itemMilestones[row.id]?.length ? <span className="block max-w-32 truncate">{itemMilestones[row.id]!.join(", ")}</span> : <None />),
          },
          { key: "created", header: t("col.created"), sort: props.createdSort, cell: (row) => <Time at={row.at} className="text-muted" /> },
          {
            key: "changes",
            header: t("history.changes"),
            desktopOnly: true,
            cell: (row) => <span className="whitespace-nowrap text-muted">{changeCount(row) > 0 ? t("history.changes.n", changeCount(row)) : t("history.changes.none")}</span>,
          },
        ]}
        actions={(row) => attachmentActions(row.attachmentId)}
        item={(row) => ({
          title: opener(row, row.reason || label("historyOp", row.op)),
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
      <HistoryDialog row={open} page={open ? itemHrefs[open.id] : undefined} milestones={open ? (itemMilestones[open.id] ?? []) : []} onClose={() => setOpen(null)} />
    </Page>
  );
}
