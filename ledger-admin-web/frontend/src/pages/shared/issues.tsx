// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import type { CodeValue } from "@/lib/types";
import {
  codeOptions, createdColumn, type DatedList, datesFilter, EmptyList, idColumn, type ListProps, milestoneColumn, milestoneFilter, MilestoneFact, type MilestoneOptions, NeedsProject, useOwnerFilter, SortMenu,
  TimeFact, updatedColumn, valueOptions,
} from "@/records/list";
import { Who } from "@/records/item/references";
import { Status } from "@/ui/status";

interface Issue {
  id: string;
  title: string;
  category: string;
  severity: string;
  status: string;
  owner: string | null;
  createdAt: string;
  updatedAt: string;
  milestones: string[];
}

interface Filters {
  q: string | null;
  status: string[] | null;
  severity: string[] | null;
  category: string[] | null;
  attention: string[] | null;
  owner: string[] | null;
  taskId: string | null;
  milestone: string | null;
}

interface Props extends ListProps<Issue, Filters>, DatedList, MilestoneOptions {
  statuses: string[];
  severities: CodeValue[];
  categories: CodeValue[];
  attentions: string[];
}

function Issues() {
  const props = useProps<Props>();
  const { choice, filter, page, paging } = props;
  const { Filters, Records, Pager } = useKit();
  const names = useNames();
  const owner = useOwnerFilter(filter.owner, names.session);
  const severity = (code: string) => <Status tone={code === "P1" ? "bad" : code === "P2" ? "warn" : "neutral"}>{names.code("ISSUE_SEVERITY", code)}</Status>;
  return (
    <>
      <Filters
        path="/issues"
        keep={{ project: choice.selected }}
        search={{ name: "q", label: t("ui.findInList"), value: filter.q }}
        filters={[
          { type: "select", name: "status", multiple: true, label: t("common.status"), value: filter.status, options: valueOptions("issueStatus", props.statuses) },
          { type: "select", name: "severity", multiple: true, label: t("common.severity"), value: filter.severity, options: codeOptions(props.severities) },
          { more: true, type: "select", name: "category", multiple: true, label: t("common.category"), value: filter.category, options: codeOptions(props.categories) },
          milestoneFilter(props, filter.milestone),
          { more: true, type: "select", name: "attention", multiple: true, label: t("common.attention"), value: filter.attention, options: valueOptions("attention", props.attentions) },
          datesFilter(props.dates),
          owner,
          { more: true, type: "text", name: "taskId", label: t("issues.taskId"), value: filter.taskId, placeholder: t("issues.taskId.placeholder", `${choice.selected}-T-0001`) },
        ]}
      >
        {/* the short names, so that the button of a phone tells the whole order */}
        <SortMenu sorts={[{ name: t("col.createdShort"), sort: props.createdSort }, { name: t("col.updatedShort"), sort: props.updatedSort }]} />
      </Filters>
      <Records
        name="issues"
        paged
        label={t("issues.title")}
        rows={page.items}
        rowKey={(issue) => issue.id}
        href={(issue) => `/issues/${encodeURIComponent(issue.id)}`}
        columns={[
          idColumn(),
          { key: "title", header: t("col.title"), main: true, cell: (issue) => issue.title },
          { key: "status", header: t("common.status"), essential: true, cell: (issue) => <Status state={issue.status}>{label("issueStatus", issue.status)}</Status> },
          { key: "severity", header: t("common.severity"), cell: (issue) => severity(issue.severity) },
          { key: "category", header: t("common.category"), desktopOnly: true, largeOnly: true, cell: (issue) => names.code("ISSUE_CATEGORY", issue.category) },
          milestoneColumn(),
          { key: "owner", header: t("common.owner"), desktopOnly: true, largeOnly: true, cell: (issue) => <Who id={issue.owner} className="max-w-40" /> },
          updatedColumn(props.updatedSort),
          createdColumn(props.createdSort),
        ]}
        item={(issue) => ({
          title: issue.title,
          subtitle: issue.id,
          status: <Status state={issue.status}>{label("issueStatus", issue.status)}</Status>,
          facts: [
            names.code("ISSUE_SEVERITY", issue.severity),
            issue.milestones.length > 0 && <MilestoneFact key="milestone" names={issue.milestones} />,
            // the date that the list is sorted by, or the order could not be read from the rows
            props.createdSort?.ariaSort ? <TimeFact key="created" name={t("col.createdShort")} at={issue.createdAt} /> : <TimeFact key="updated" name={t("col.updatedShort")} at={issue.updatedAt} />,
          ],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} total={page.matchingCount} shown={page.items.length} sizes={props.sizes} />
    </>
  );
}

export default function IssuesPage() {
  const { Page } = useKit();
  return (
    <Page title={t("nav.issues")}>
      <NeedsProject>
        <Issues />
      </NeedsProject>
    </Page>
  );
}
