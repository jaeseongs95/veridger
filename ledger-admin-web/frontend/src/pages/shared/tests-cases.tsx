// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { CodeValue, Paging, ProjectChoice } from "@/lib/types";
import { anyOption } from "@/records/filters";
import { codeOptions, EmptyList, latestMilestone, NeedsProject, valueOptions } from "@/records/list";
import { Status } from "@/ui/status";
import { Code, None, TextLink, Time } from "@/ui/text";
import { TestsDisabled } from "../parts/tests/disabled";
import { TestTabs } from "../parts/tests/tabs";
import { TagsDialog } from "../parts/tests/tags-dialog";
import { type CaseItem } from "../parts/tests/types";

interface Props {
  choice: ProjectChoice;
  testsEnabled: boolean;
  filter: {
    milestoneId: string | null;
    kind: string | null;
    state: string | null;
    priority: string | null;
    tag: string | null;
    withoutTest: boolean | null;
    unlinked: boolean | null;
    q: string | null;
  };
  milestones?: { id: string; name: string }[];
  tags?: { code: string; name: string; state: string }[];
  caseKinds: CodeValue[];
  caseStates: string[];
  priorities: string[];
  page: { items: CaseItem[] };
  paging: Paging;
  sizes: number[];
  hasFilters: boolean;
  resetHref: string;
  listHref: string;
  tagsOpen: boolean;
  dialogRefused?: boolean;
}

/** A title is cut where the list has no summary of its own. */
const short = (title: string) => {
  const characters = [...title];
  return characters.length > 80 ? `${characters.slice(0, 80).join("")}…` : title;
};

function Cases() {
  const props = useProps<Props>();
  const { choice, filter, page, paging } = props;
  const { Filters, Records, Pager } = useKit();
  const names = useNames();
  const caseHref = (one: CaseItem) => href(`/tests/${encodeURIComponent(one.id)}`, { from: props.listHref });
  const kind = (one: CaseItem) => names.code("TEST_CASE_KIND", one.kindCode);
  const state = (one: CaseItem) => <Status tone={one.state === "ACTIVE" ? "good" : "neutral"}>{label("testCaseState", one.state)}</Status>;
  const priority = (one: CaseItem) => one.priority && <Status state={one.priority}>{one.priority}</Status>;
  return (
    <>
      <Filters
        path="/tests"
        keep={{ project: choice.selected }}
        search={{ name: "q", label: t("tests.cases.search"), value: filter.q }}
        filters={[
          { type: "select", name: "milestoneId", label: t("milestones.column"), value: filter.milestoneId, options: [anyOption(), ...(props.milestones ?? []).map((one) => ({ value: one.id, label: one.name }))] },
          { type: "select", name: "kind", label: t("tests.cases.kind"), value: filter.kind, options: codeOptions(props.caseKinds) },
          { type: "select", name: "state", label: t("common.state"), value: filter.state, options: valueOptions("testCaseState", props.caseStates) },
          { type: "select", name: "priority", label: t("tests.cases.priority"), value: filter.priority, options: valueOptions("testCasePriority", props.priorities) },
          {
            type: "select",
            name: "tag",
            label: t("tests.cases.tag"),
            value: filter.tag,
            options: [anyOption(), ...(props.tags ?? []).map((tag) => ({ value: tag.code, label: tag.state === "ACTIVE" ? tag.name : `${tag.name} (${label("testTagState", tag.state)})` }))],
          },
          { type: "check", name: "withoutTest", label: t("tests.cases.withoutTest"), value: filter.withoutTest === true },
          { type: "check", name: "unlinked", label: t("tests.cases.unlinked"), value: filter.unlinked === true },
        ]}
      />
      <Records
        name="test-cases"
        paged
        label={t("tests.cases.title")}
        rows={page.items}
        rowKey={(one) => one.id}
        href={caseHref}
        columns={[
          { key: "title", header: t("tests.cases.summary"), main: true, cell: (one) => <span title={one.title}>{one.summary ?? short(one.title)}</span> },
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.id}</Code> },
          { key: "kind", header: t("tests.cases.kind"), wideOnly: true, cell: kind },
          { key: "priority", header: t("tests.cases.priority"), desktopOnly: true, cell: (one) => priority(one) || <None /> },
          {
            key: "milestones",
            header: t("milestones.column"),
            cell: (one) => {
              const [newest, ...others] = one.milestones;
              if (!newest) return <None />;
              return (
                <span className="flex gap-2">
                  <TextLink href={href("/tests", { project: choice.selected, milestoneId: newest.milestoneId })}>{newest.milestoneName}</TextLink>
                  {others.length > 0 && (
                    <TextLink href={`${caseHref(one)}#links`}>
                      {t("tests.cases.milestonesMore", others.length)}
                      <span className="sr-only"> {t("tests.cases.milestones")}</span>
                    </TextLink>
                  )}
                </span>
              );
            },
          },
          { key: "state", header: t("common.state"), cell: state },
          { key: "created", header: t("col.created"), desktopOnly: true, cell: (one) => <Time at={one.createdAt} className="text-muted" /> },
        ]}
        item={(one) => ({
          title: one.summary ?? short(one.title),
          subtitle: one.id,
          status: state(one),
          facts: [kind(one), priority(one), latestMilestone(one.milestones.map((milestone) => milestone.milestoneName))],
        })}
        empty={<EmptyList filtered={props.hasFilters} resetHref={props.resetHref} />}
      />
      <Pager paging={paging} shown={page.items.length} sizes={props.sizes} />
    </>
  );
}

export default function TestCasesPage() {
  const { choice, testsEnabled, tagsOpen, dialogRefused } = useProps<Props>();
  const { Page } = useKit();
  const [tags, setTags] = useState(tagsOpen || dialogRefused === true);
  return (
    <Page
      title={t("nav.tests")}
      tabs={<TestTabs current="tests" project={choice.selected} />}
      primary={testsEnabled ? { label: t("tests.cases.add"), icon: <Plus />, href: href("/tests/new", { project: choice.selected }) } : undefined}
      actions={[testsEnabled && { label: t("tests.cases.tagsManage"), onSelect: () => setTags(true) }]}
    >
      <NeedsProject>{testsEnabled ? <Cases /> : <TestsDisabled />}</NeedsProject>
      {testsEnabled && <TagsDialog open={tags} onClose={() => setTags(false)} />}
    </Page>
  );
}
