// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import type { CodeValue } from "@/lib/types";
import { useFileButtons } from "@/records/file-buttons";
import { anyOption } from "@/records/filters";
import {
  codeOptions,
  type DatedList,
  datesFilter,
  EmptyList,
  type ListProps,
  milestoneFilter,
  type MilestoneOptions,
  valueOptions,
} from "@/records/list";
import { Status } from "@/ui/status";
import { None, TextLink, Time } from "@/ui/text";
import { Target } from "../parts/records/targets";

interface Deliverable {
  id: number;
  target: string;
  targetId: string;
  projectId: string | null;
  targetTitle: string | null;
  kind: string;
  summary: string | null;
  checkResult: string | null;
  attachmentId: string | null;
  by: string;
  at: string;
}

interface Filters {
  project: string | null;
  milestone: string | null;
  target: string[] | null;
  kind: string[] | null;
  check: string[] | null;
  attachment: string | null;
  targetId: string | null;
  q?: string | null;
}

interface Props extends ListProps<Deliverable, Filters>, Pick<DatedList, "dates">, MilestoneOptions {
  targets: string[];
  kinds: CodeValue[];
  checks: string[];
  attachmentChoices: string[];
  projectNames: Record<string, string>;
  listHref: string;
}

export default function DeliverablesPage() {
  const props = useProps<Props>();
  const { filter, page, paging, projectNames } = props;
  const { Page, Filters, Records, Pager, sheet } = useKit();
  const names = useNames();
  const files = useFileButtons<Deliverable>((one) => `#${one.id}`);
  const title = (one: Deliverable) => one.summary || one.targetTitle || one.targetId;
  // a column of files says nothing on a page without one
  const attached = page.items.some((one) => one.attachmentId);
  const check = (one: Deliverable) =>
    one.checkResult ? <Status state={one.checkResult}>{label("checkResult", one.checkResult)}</Status> : <None />;
  const target = (one: Deliverable) => (
    <Target entity={one.target} id={one.targetId} page={one.projectId ? recordHref(one.target, one.targetId) : null} />
  );
  return (
    // the order is fixed, so the page says it rather than offering a sort
    <Page title={t("nav.deliverables")} description={t("deliverables.order")}>
      <Filters
        path="/deliverables"
        keep={{ project: filter.project }}
        search={{ name: "q", label: t("deliverables.search"), value: filter.q ?? null }}
        filters={[
          milestoneFilter(props, filter.milestone),
          {
            type: "select",
            name: "target",
            multiple: true,
            label: t("deliverables.target"),
            value: filter.target,
            options: valueOptions("entity", props.targets),
          },
          // beside the kind of the target, so that it is not the last one below the fold of a phone's sheet
          { type: "text", name: "targetId", label: t("deliverables.targetId"), value: filter.targetId, more: true },
          {
            type: "select",
            name: "kind",
            multiple: true,
            label: t("deliverables.kind"),
            value: filter.kind,
            options: codeOptions(props.kinds),
            more: true,
          },
          {
            type: "select",
            name: "check",
            multiple: true,
            label: t("deliverables.check"),
            value: filter.check,
            options: [
              anyOption(),
              ...props.checks.map((value) => ({
                value,
                label: value === "none" ? t("deliverables.check.none") : label("checkResult", value),
              })),
            ],
          },
          {
            type: "select",
            name: "attachment",
            label: t("deliverables.attachment.filter"),
            value: filter.attachment,
            options: valueOptions("deliverableAttachment", props.attachmentChoices),
            more: true,
          },
          datesFilter(props.dates, true),
        ]}
      />
      <Records
        name="deliverables"
        paged
        label={t("nav.deliverables")}
        rows={page.items}
        rowKey={(one) => one.id}
        href={(one) => href(`/deliverables/${one.id}`, { from: props.listHref })}
        columns={[
          { key: "id", header: t("col.no"), cell: (one) => <span className="font-mono text-muted">#{one.id}</span> },
          { key: "summary", header: t("deliverables.summary"), main: true, cell: title },
          {
            key: "target",
            header: t("deliverables.target"),
            essential: true,
            cell: (one) => <span title={one.targetTitle ?? undefined}>{target(one)}</span>,
          },
          { key: "kind", wideOnly: true, header: t("deliverables.kind"), cell: (one) => names.code("DELIVERABLE_KIND", one.kind) },
          { key: "check", header: t("deliverables.check"), cell: check },
          { ...files.column, hidden: !attached },
          {
            key: "project",
            hidden: !!filter.project,
            header: t("common.project"),
            desktopOnly: true,
            cell: (one) =>
              one.projectId ? (
                <TextLink href={href("/deliverables", { project: one.projectId })}>{projectNames[one.projectId] ?? one.projectId}</TextLink>
              ) : (
                <None />
              ),
          },
          {
            key: "by",
            header: t("deliverables.by"),
            desktopOnly: true,
            cell: (one) => <span className="block w-max max-w-40 whitespace-normal break-words">{names.session(one.by, one.at)}</span>,
          },
          { key: "at", header: t("deliverables.recordedAt"), essential: true, cell: (one) => <Time at={one.at} className="text-muted" /> },
        ]}
        actions={sheet ? files.actions : undefined}
        item={(one) => ({
          title: title(one),
          subtitle: `#${one.id} · ${label("entity", one.target)} ${one.targetId}`,
          status: one.checkResult ? check(one) : undefined,
          facts: [
            names.code("DELIVERABLE_KIND", one.kind),
            one.attachmentId ? t("deliverables.attachment.yes") : null,
            <Time key="at" at={one.at} />,
          ],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
    </Page>
  );
}
