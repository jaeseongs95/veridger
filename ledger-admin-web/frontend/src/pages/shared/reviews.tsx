// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { BookOpen } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { stateLabel, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { type ListProps, valueOptions } from "@/records/list";
import { Dialog } from "@/ui/dialog";
import { Select } from "@/ui/field";
import { Empty, Tabs } from "@/ui/layout";
import { Status } from "@/ui/status";
import { None, Time } from "@/ui/text";
import { Target } from "../parts/records/targets";

interface Work {
  historyId: number;
  entity: string;
  id: string;
  projectId: string;
  title: string;
  state: string;
  author: string;
  at: string;
  reason: string | null;
}

type Props = Omit<ListProps<Work, { project: string | null; kind?: string | null; q?: string | null }>, "hasFilters" | "resetHref"> & {
  show: "waiting" | "returned";
  counts: { waiting: number; returned: number };
  projectNames: Record<string, string>;
  guidelinesInEffect: boolean;
};

export default function ReviewsPage() {
  const { filter, page, paging, sizes, show, counts, projectNames, guidelinesInEffect } = useProps<Props>();
  const { Page, Filters, Records, Pager, device, sheet } = useKit();
  const kinds = valueOptions("entity", ["issue", "spec", "task"]);
  const names = useNames();
  const [open, setOpen] = useState<Work | null>(null);
  const state = (work: Work) => <Status state={work.state}>{stateLabel(work.entity, work.state)}</Status>;
  return (
    <Page
      title={t("nav.reviews")}
      description={
        <>
          <span className="block">{t(guidelinesInEffect ? "reviews.inEffect" : "reviews.none")}</span>
          {/* the order is fixed, so the page says it rather than offering a sort */}
          <span className="block">{t(`reviews.order.${show}`)}</span>
        </>
      }
      // with its sign the only action stands on the bar of a phone, not behind a menu
      actions={[{ label: t("reviews.guidelines.open"), icon: <BookOpen />, href: "/reviews/guidelines" }]}
      tabs={
        <Tabs
          label={t("reviews.show")}
          // both stay, with their numbers: a single tab would not say that the other kind exists and is empty
          tabs={(["waiting", "returned"] as const).map((one) => ({ label: t(`reviews.show.${one}`), count: counts[one], href: href("/reviews", { project: filter.project, show: one, kind: filter.kind, q: filter.q }), current: show === one }))}
        />
      }
    >
      {/* one choice does not need a sheet and its button: a phone has it beside the search */}
      <Filters
        path="/reviews"
        keep={{ project: filter.project, show, kind: sheet ? filter.kind : undefined }}
        search={{ name: "q", label: t("reviews.search"), value: filter.q ?? null }}
        filters={sheet ? [] : [{ type: "select", name: "kind", label: t("reviews.kind"), value: filter.kind ?? null, options: kinds }]}
      >
        {sheet && (
          <Select
            aria-label={t("reviews.kind")}
            className="w-36"
            value={filter.kind ?? ""}
            options={[{ value: "", label: t("reviews.kind.any") }, ...kinds.slice(1)]}
            onChange={(event) => router.get(href("/reviews", { project: filter.project, show, q: filter.q, kind: event.target.value }), {}, { preserveState: true, preserveScroll: true })}
          />
        )}
      </Filters>
      <Records
        name="reviews"
        paged
        label={t("reviews.title")}
        rows={page.items}
        rowKey={(work) => work.historyId}
        href={(work) => recordHref(work.entity, work.id)}
        columns={[
          { key: "id", header: t("col.id"), cell: (work) => <Target entity={work.entity} id={work.id} /> },
          { key: "title", header: t("col.title"), main: true, cell: (work) => work.title },
          { key: "project", header: t("common.project"), hidden: !!filter.project, desktopOnly: true, cell: (work) => projectNames[work.projectId] ?? work.projectId },
          { key: "state", header: t("reviews.col.state"), essential: true, cell: state },
          { key: "by", header: t(`reviews.col.by.${show}`), desktopOnly: true, cell: (work) => <span className="block max-w-40 truncate">{names.session(work.author, work.at)}</span> },
          { key: "at", header: t(`reviews.col.at.${show}`), essential: true, cell: (work) => <Time at={work.at} className="text-muted" /> },
          {
            key: "reason",
            header: t("reviews.col.reason"),
            desktopOnly: true,
            // elsewhere the action of the row opens it, so the column is no hidden one to count
            hidden: device !== "desktop",
            cell: (work) =>
              work.reason ? (
                <button type="button" aria-haspopup="dialog" onClick={() => setOpen(work)} className="block min-h-6 max-w-60 truncate text-left underline-offset-3 hover:underline touch:min-h-11">
                  {work.reason}
                </button>
              ) : (
                <None />
              ),
          },
        ]}
        // the desktop shows the reason in its column, which opens it; a narrower list has no such column
        actions={device === "desktop" ? undefined : (work) => (work.reason ? [{ label: t("reviews.col.reason"), onSelect: () => setOpen(work) }] : [])}
        item={(work) => ({
          title: work.title,
          subtitle: work.id,
          status: state(work),
          facts: [!filter.project && (projectNames[work.projectId] ?? work.projectId), names.session(work.author, work.at), <Time key="at" at={work.at} />],
        })}
        empty={<Empty title={t(filter.kind || filter.q ? "reviews.empty.filtered" : `reviews.empty.${show}`)} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={sizes} />
      {open && (
        <Dialog open onClose={() => setOpen(null)} title={t("reviews.col.reason")} description={`${open.id} · ${open.title}`}>
          <p className="break-words whitespace-pre-wrap">{open.reason}</p>
        </Dialog>
      )}
    </Page>
  );
}
