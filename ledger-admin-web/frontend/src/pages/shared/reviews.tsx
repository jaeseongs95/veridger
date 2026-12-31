// SPDX-License-Identifier: AGPL-3.0-or-later
import { BookOpen } from "lucide-react";
import { useState } from "react";
import { SelectPill } from "@/devices/bar-filters";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { stateLabel, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { chosenOf, useFilters } from "@/records/filters";
import { type ListProps, valueOptions } from "@/records/list";
import { ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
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

type Props = Omit<ListProps<Work, { project: string | null }>, "hasFilters" | "resetHref"> & {
  /** The kinds and the search that narrow the list. */
  kind: string[] | null;
  q: string | null;
  show: "waiting" | "returned";
  counts: { waiting: number; returned: number };
  projectNames: Record<string, string>;
  guidelinesInEffect: boolean;
};

export default function ReviewsPage() {
  const { filter, kind, q, page, paging, sizes, show, counts, projectNames, guidelinesInEffect } = useProps<Props>();
  const { Page, Filters, Records, Pager, device, sheet } = useKit();
  const kinds = valueOptions("entity", ["issue", "spec", "task"]);
  const names = useNames();
  const [open, setOpen] = useState<Work | null>(null);
  const state = (work: Work) => <Status state={work.state}>{stateLabel(work.entity, work.state)}</Status>;
  // one choice does not need a sheet and its button: a phone has it beside the search, as a filter of its own that a reset clears too
  const kindFilter = { type: "select" as const, multiple: true, name: "kind", label: t("reviews.kind"), value: kind ?? null };
  const narrowing = {
    path: "/reviews",
    keep: { project: filter.project, show },
    own: sheet ? { kind } : {},
    search: { name: "q", label: t("reviews.search"), value: q ?? null },
    filters: sheet ? [] : [{ ...kindFilter, options: kinds }],
  };
  const { open: apply, resetHref } = useFilters(narrowing);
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
      // the head of a phone has room for icons only, and a book alone does not say where it leads: without it the name stands in the menu
      actions={[{ label: t("reviews.guidelines.open"), icon: device === "phone" ? undefined : <BookOpen />, href: "/reviews/guidelines" }]}
      tabs={
        <Tabs
          label={t("reviews.show")}
          // both stay: a single tab would not say that the other kind exists. A kind with nothing shows no number to the eye
          tabs={(["waiting", "returned"] as const).map((one) => ({
            label: t(`reviews.show.${one}`),
            count: counts[one],
            quietCount: counts[one] === 0,
            href: href("/reviews", { project: filter.project, show: one, kind, q }),
            current: show === one,
          }))}
        />
      }
    >
      <Filters {...narrowing}>
        {sheet && (
          <SelectPill filter={{ ...kindFilter, options: [{ value: "", label: t("reviews.kind.any") }, ...kinds.slice(1)] }} open={apply} />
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
          {
            key: "project",
            header: t("common.project"),
            hidden: !!filter.project,
            desktopOnly: true,
            cell: (work) => projectNames[work.projectId] ?? work.projectId,
          },
          { key: "state", header: t("reviews.col.state"), essential: true, cell: state },
          {
            key: "by",
            header: t(`reviews.col.by.${show}`),
            desktopOnly: true,
            cell: (work) => (
              <span className="block w-max max-w-40 whitespace-normal break-words">{names.session(work.author, work.at)}</span>
            ),
          },
          { key: "at", header: t(`reviews.col.at.${show}`), essential: true, cell: (work) => <Time at={work.at} className="text-muted" /> },
          {
            key: "reason",
            header: t("reviews.col.reason"),
            desktopOnly: true,
            // elsewhere the action of the row opens it, so the column is no hidden one to count
            hidden: device !== "desktop",
            cell: (work) =>
              work.reason ? (
                <button
                  type="button"
                  aria-haspopup="dialog"
                  onClick={() => setOpen(work)}
                  className="block min-h-6 max-w-60 truncate text-left underline-offset-3 hover:underline touch:min-h-11"
                >
                  {work.reason}
                </button>
              ) : (
                <None />
              ),
          },
        ]}
        // the desktop shows the reason in its column, which opens it; a narrower list has no such column
        actions={
          device === "desktop"
            ? undefined
            : (work) => (work.reason ? [{ label: t("reviews.col.reason"), onSelect: () => setOpen(work) }] : [])
        }
        item={(work) => ({
          title: work.title,
          subtitle: work.id,
          status: state(work),
          facts: [
            !filter.project && (projectNames[work.projectId] ?? work.projectId),
            names.session(work.author, work.at),
            <Time key="at" at={work.at} />,
          ],
        })}
        empty={
          chosenOf(kind).length > 0 || q ? (
            <Empty title={t("reviews.empty.filtered")} action={<ButtonLink href={resetHref}>{t("common.resetFilters")}</ButtonLink>} />
          ) : (
            <Empty title={t(`reviews.empty.${show}`)} />
          )
        }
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
