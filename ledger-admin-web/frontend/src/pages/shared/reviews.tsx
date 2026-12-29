// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { stateLabel, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { type ListProps } from "@/records/list";
import { Dialog } from "@/ui/dialog";
import { Empty, Tabs } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Time } from "@/ui/text";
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
  show: "waiting" | "returned";
  counts: { waiting: number; returned: number };
  projectNames: Record<string, string>;
  guidelinesInEffect: boolean;
};

export default function ReviewsPage() {
  const { filter, page, paging, sizes, show, counts, projectNames, guidelinesInEffect } = useProps<Props>();
  const { Page, Records, Pager } = useKit();
  const names = useNames();
  const [open, setOpen] = useState<Work | null>(null);
  const state = (work: Work) => <Status state={work.state}>{stateLabel(work.entity, work.state)}</Status>;
  return (
    <Page
      title={t("nav.reviews")}
      description={t(guidelinesInEffect ? "reviews.inEffect" : "reviews.none")}
      actions={[{ label: t("reviews.guidelines.open"), href: "/reviews/guidelines" }]}
      tabs={
        <Tabs
          label={t("reviews.show")}
          tabs={(["waiting", "returned"] as const).map((one) => ({ label: t(`reviews.show.${one}`), count: counts[one], href: href("/reviews", { project: filter.project, show: one }), current: show === one }))}
        />
      }
    >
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
          { key: "state", header: t("reviews.col.state"), cell: state },
          { key: "by", header: t(`reviews.col.by.${show}`), desktopOnly: true, cell: (work) => <span className="block max-w-40 truncate">{names.session(work.author, work.at)}</span> },
          { key: "at", header: t(`reviews.col.at.${show}`), cell: (work) => <Time at={work.at} className="text-muted" /> },
          { key: "reason", header: t("reviews.col.reason"), desktopOnly: true, cell: (work) => <span title={work.reason ?? undefined} className="block max-w-60 truncate">{work.reason}</span> },
        ]}
        actions={(work) => (work.reason ? [{ label: t("reviews.col.reason"), onSelect: () => setOpen(work) }] : [])}
        item={(work) => ({
          title: work.title,
          subtitle: work.id,
          status: state(work),
          facts: [!filter.project && (projectNames[work.projectId] ?? work.projectId), names.session(work.author, work.at), <Time key="at" at={work.at} />],
        })}
        empty={<Empty title={t(`reviews.empty.${show}`)} />}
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
