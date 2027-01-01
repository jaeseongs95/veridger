// SPDX-License-Identifier: AGPL-3.0-or-later
// The rows of the tab of the milestone that is open.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { askedFor } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { label, stateLabel, useNames } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { chosenOf, useLimit } from "@/records/filters";
import { ButtonLink } from "@/ui/button";
import { Empty } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { Status } from "@/ui/status";
import { Code, None, TextLink, Time } from "@/ui/text";
import { workspaceHref } from "../milestones/model";
import { shortTitle } from "../tests/types";
import { type Case, isItemKind, type Item, type WorkspaceProps } from "./types";

/** Why the tab has no rows, and the way to the rows that there are. */
export function NoRows() {
  const { milestone, project, kind, q, shown, view, views = [] } = useProps<WorkspaceProps>();
  const base = { kind, limit: useLimit() };
  // useLimit draws this again when something is asked for
  const chosenView = askedFor("/milestones/workspace")?.get("view") ?? view;
  // an address with an empty choice arrives as an empty list, which narrows nothing
  if (q || chosenOf(shown.runState).length > 0 || chosenOf(shown.runSource).length > 0) {
    return <Empty title={t("milestones.none.match")} action={<ButtonLink href={workspaceHref(project, milestone.id, { ...base, view: chosenView })}>{t("milestones.none.reset")}</ButtonLink>} />;
  }
  if (kind === "test_run") return <Empty title={t("milestones.none.runs")} />;
  const all = views.at(-1)?.count ?? 0;
  return (
    <Empty
      title={t(all === 0 ? "milestones.none.linked" : "milestones.none.left")}
      action={all > 0 && <ButtonLink href={workspaceHref(project, milestone.id, { ...base, view: "all" })}>{t("milestones.none.showAll", all)}</ButtonLink>}
    />
  );
}

/** What the question before an unlink names: the number of the record and what it is called. */
export type Unlink = (id: string, title: string) => void;

export function ItemRows({ unlink }: { unlink: Unlink }) {
  const { items = [], kind } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const names = useNames();
  if (!isItemKind(kind)) return null;
  const state = (item: Item) => <Status state={item.state}>{stateLabel(kind, item.state)}</Status>;
  // the two highest severities stand out, as in the list of the issues
  const severity = (item: Item) => <Status tone={item.severity === "P1" ? "bad" : item.severity === "P2" ? "warn" : "neutral"}>{names.code("ISSUE_SEVERITY", item.severity)}</Status>;
  // it takes a record out of the milestone, so it waits in the menu of the row instead of standing on every row
  const actions = (item: Item): Action[] => [{ label: t("milestones.unlinkMenu"), danger: true, onSelect: () => unlink(item.id, item.title) }];
  return (
    <Records
      name={`workspace-${kind}s`}
      paged
      label={t(`milestones.tabs.${kind}`)}
      rows={items}
      rowKey={(item) => item.id}
      href={(item) => recordHref(kind, item.id)}
      columns={[
        { key: "id", header: t("col.id"), cell: (item) => <Code className="text-muted">{item.id}</Code> },
        { key: "title", header: t("col.title"), main: true, cell: (item) => item.title },
        { key: "state", header: t("common.state"), essential: true, cell: state },
        ...(kind === "issue" ? [{ key: "severity", header: t("common.severity"), cell: severity }] : []),
      ]}
      item={(item) => ({ title: item.title, subtitle: item.id, status: state(item), facts: [kind === "issue" && severity(item)] })}
      actions={actions}
      empty={<NoRows />}
    />
  );
}

export function CaseRows({ unlink }: { unlink?: Unlink }) {
  const { cases = [], caseSummaries = {}, shownHref } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const names = useNames();
  const standing = (value: string) => (
    <Status state={value} tone={value === "UNSTABLE" ? "warn" : undefined}>
      {label("testStanding", value)}
    </Status>
  );
  const run = (id: string | null) => (id ? <TextLink href={href(`/tests/runs/${encodeURIComponent(id)}`, { from: shownHref })}>{id}</TextLink> : <None />);
  // a list shows what a case is about in brief; the whole title is on its page
  const brief = (one: Case) => caseSummaries[one.caseId] ?? shortTitle(one.title);
  return (
    <Records
      name="workspace-cases"
      paged
      label={t("milestones.tabs.test_case")}
      rows={cases}
      rowKey={(one) => one.caseId}
      href={(one) => recordHref("test_case", one.caseId)}
      columns={[
        { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.caseId}</Code> },
        { key: "title", header: t("tests.cases.summary"), main: true, cell: (one) => <span title={one.title}>{brief(one)}</span> },
        { key: "kind", header: t("col.kind"), cell: (one) => names.code("TEST_CASE_KIND", one.kindCode) },
        { key: "state", header: t("common.state"), essential: true, cell: (one) => standing(one.standing) },
        { key: "run", header: t("milestones.lastRun"), cell: (one) => run(one.lastRunId) },
      ]}
      item={(one) => ({ title: brief(one), subtitle: one.caseId, status: standing(one.standing), facts: [names.code("TEST_CASE_KIND", one.kindCode), one.lastRunId] })}
      actions={unlink && ((one) => [{ label: t("milestones.unlinkMenu"), danger: true, onSelect: () => unlink(one.caseId, brief(one)) }])}
      empty={<NoRows />}
    />
  );
}

/** The cases that left before they were met, each with who took it out of what and why; too long for a line of a table. */
export function DroppedRows() {
  const { droppedCases = [], caseSummaries = {} } = useProps<WorkspaceProps>();
  const names = useNames();
  if (droppedCases.length === 0) return <NoRows />;
  return (
    <ul aria-label={t("milestones.dropped")} className="divide-y rounded-lg border bg-surface">
      {droppedCases.map((one) => (
        <li key={one.caseId} className="space-y-2 p-4">
          <p className="flex flex-wrap gap-x-3">
            <TextLink href={`/tests/${encodeURIComponent(one.caseId)}`} className="font-mono text-[0.92em]">
              {one.caseId}
            </TextLink>
            <span className="font-medium" title={one.title}>
              {caseSummaries[one.caseId] ?? shortTitle(one.title)}
            </span>
          </p>
          <p className="text-xs text-muted">{t("milestones.dropped.what")}</p>
          <ul className="space-y-2">
            {one.drops.map((drop) => {
              const owner = recordHref(drop.ownerKind, drop.ownerId);
              return (
                <li key={`${drop.ownerKind}${drop.ownerId}${drop.droppedAt}`}>
                  <p className="flex flex-wrap gap-x-3 text-sm">
                    {drop.ownerKind === "MILESTONE" || !owner ? <span>{t("milestones.dropped.milestone")}</span> : <TextLink href={owner}>{drop.ownerId}</TextLink>}
                    <span className="text-muted">{names.session(drop.droppedBy, drop.droppedAt)}</span>
                    <Time at={drop.droppedAt} className="text-muted" />
                  </p>
                  <p className="whitespace-pre-wrap">{drop.reason}</p>
                </li>
              );
            })}
          </ul>
        </li>
      ))}
    </ul>
  );
}
