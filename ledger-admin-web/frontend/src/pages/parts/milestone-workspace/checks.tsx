// SPDX-License-Identifier: AGPL-3.0-or-later
// What to look at before the release: the purposes, the work rules, how far the records are checked. A button that says how many
// purposes are not checked and how many rules there are opens them in a popup, one tab each, so the list of the page stays in place.
import { ChevronLeft, ChevronRight } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { takeFocus } from "@/ui/focus";
import { Facts } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { Parts } from "@/ui/parts";
import { Status } from "@/ui/status";
import { useStepBack } from "@/ui/step-back";
import { Code, TextLink } from "@/ui/text";
import type { PurposeCheck, RecordCoverage, Rule, WorkspaceProps } from "./types";

const standingOf = (check: PurposeCheck) => <Status state={check.standing}>{label("purposeStanding", check.standing)}</Status>;

/**
 * The text of a row that opens: one line, with the mark that there is more behind it. The mark leads the text, so that it stands at
 * the same place in every row; after texts of different lengths it would not.
 */
const Opens = ({ children }: { children: ReactNode }) => (
  <span className="flex min-w-0 items-center gap-1">
    <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted" />
    <span className="min-w-0 truncate">{children}</span>
  </span>
);

/** The whole of one row in the place of the list, in the same popup: a popup on a popup hides where one is. */
function One({ title, back, children }: { title: string; back: () => void; children: ReactNode }) {
  return (
    <div className="space-y-3">
      <Button ref={takeFocus} look="ghost" icon={<ChevronLeft />} onClick={back}>
        {t("milestones.checks.back")}
      </Button>
      <h3 className="font-semibold">{title}</h3>
      {children}
    </div>
  );
}

/** How many rows a popup starts with; a list of dozens is longer than the screen. */
const FIRST = 5;

/** The first rows of a list in a popup, and the way to all of them. */
function useFirst<T>(rows: T[]) {
  const [all, setAll] = useState(false);
  // one or two rows more are shown at once: the button would take the same room
  const whole = all || rows.length <= FIRST + 2;
  return {
    shown: whole ? rows : rows.slice(0, FIRST),
    more: !whole && <Button onClick={() => setAll(true)}>{t("milestones.checks.showAll", rows.length)}</Button>,
  };
}

/** The purposes that are not checked stand first. A row shows the beginning of its sentence and opens the whole of it. */
function Purposes({ checks }: { checks: PurposeCheck[] }) {
  const { project, milestone } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const step = useStepBack();
  const rows = checks.toSorted((a, b) => Number(a.standing === "CHECKED") - Number(b.standing === "CHECKED"));
  const check = checks.find((one) => one.purpose.id === opened);
  const { shown, more } = useFirst(rows);
  return (
    <>
      {check && (
        <One title={check.purpose.id} back={() => step.back(() => setOpened(null))}>
          {standingOf(check)}
          <p className="break-words whitespace-pre-wrap">{check.purpose.text}</p>
        </One>
      )}
      {/* the list stays behind the opened one, so that going back keeps its page */}
      <div hidden={!!check} onFocus={step.onFocus} className="space-y-3">
        <TextLink href={href("/purposes", { project, milestone: milestone.name })}>{t("milestones.purposes.open")}</TextLink>
        <Records
          name="workspace-purposes"
          label={t("milestones.purposes")}
          rows={shown}
          rowKey={(one) => one.purpose.id}
          onOpen={(one) => setOpened(one.purpose.id)}
          columns={[
            { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.purpose.id}</Code> },
            { key: "state", header: t("common.state"), cell: standingOf },
            { key: "text", header: t("nav.purposes"), main: true, cell: (one) => <Opens>{one.purpose.text}</Opens> },
          ]}
          item={(one) => ({ title: one.purpose.text, subtitle: one.purpose.id, status: standingOf(one) })}
          empty={null}
        />
        {more}
      </div>
    </>
  );
}

/** The strongest rules first. */
const LEVELS = ["MUST", "SHOULD", "MAY"];

/** One rule at a time is read: a row opens its text. */
function Rules({ rules }: { rules: Rule[] }) {
  const { project } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const step = useStepBack();
  const rule = rules.find((one) => one.ruleId === opened);
  const rows = rules.toSorted((a, b) => LEVELS.indexOf(a.level) - LEVELS.indexOf(b.level));
  const { shown, more } = useFirst(rows);
  return (
    <>
      {rule && (
        <One title={rule.title} back={() => step.back(() => setOpened(null))}>
          <p className="text-sm text-muted">{`${rule.ruleId} · ${label("ruleLevel", rule.level)}`}</p>
          {rule.body && <Markdown text={rule.body} under={3} />}
        </One>
      )}
      <div hidden={!!rule} onFocus={step.onFocus} className="space-y-3">
        <p className="text-sm text-muted">
          {t("milestones.rules.hint")}{" "}
          <TextLink inText href={`/projects/${encodeURIComponent(project)}/rules`}>
            {t("milestones.rules.open")}
          </TextLink>
        </p>
        <Records
          name="workspace-rules"
          label={t("milestones.checks.rulesTitle")}
          rows={shown}
          rowKey={(one) => one.ruleId}
          onOpen={(one) => setOpened(one.ruleId)}
          columns={[
            { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.ruleId}</Code> },
            { key: "level", header: t("rules.field.level"), cell: (one) => label("ruleLevel", one.level) },
            { key: "title", header: t("col.title"), main: true, cell: (one) => <Opens>{one.title}</Opens> },
          ]}
          item={(one) => ({ title: one.title, subtitle: one.ruleId, facts: [label("ruleLevel", one.level)] })}
          empty={null}
        />
        {more}
      </div>
    </>
  );
}

/** One line for a kind of record; each number leads to the records that stand so. */
function Coverage({ coverage }: { coverage: RecordCoverage }) {
  const { project, milestone } = useProps<WorkspaceProps>();
  const scope = { project, milestone: milestone.name };
  return (
    <div className="space-y-4">
      <Facts
        items={coverage.kinds.map((one) => {
          const kind = one.kind.toLowerCase();
          return [
            label("entity", kind),
            <span className="flex flex-wrap gap-x-4">
              {Object.entries(one.counts)
                .filter(([, count]) => count > 0)
                .map(([standing, count]) => (
                  <TextLink key={standing} href={href("/coverage", { ...scope, kind, standing })}>
                    {label("coverageStanding", standing)} {t("overview.stats.count", count)}
                  </TextLink>
                ))}
            </span>,
          ];
        })}
      />
      <TextLink href={href("/coverage", scope)}>{t("milestones.recordCoverage.open")}</TextLink>
    </div>
  );
}

export function ReleaseChecks() {
  const { milestone, beforeReleaseRules: rules, recordCoverage, purposeChecks } = useProps<WorkspaceProps>();
  const [open, setOpen] = useState(false);
  const withRules = milestone.status === "ACTIVE" && rules.length > 0;
  if (!withRules && !recordCoverage && purposeChecks.length === 0) return null;
  const unchecked = purposeChecks.filter((check) => check.standing !== "CHECKED").length;
  const counts = [
    unchecked > 0 && t("milestones.checks.purposesShort", unchecked),
    withRules && t("milestones.checks.rules", rules.length),
    !!recordCoverage && t("milestones.recordCoverage"),
  ]
    .filter(Boolean)
    .join(" · ");
  return (
    <>
      <Button
        onClick={() => setOpen(true)}
        aria-haspopup="dialog"
        className="h-auto min-h-8 max-w-full shrink flex-wrap gap-x-2 gap-y-0 py-1 whitespace-normal touch:min-h-11"
      >
        <span>{t("milestones.checks.title")}</span>
        {counts && <span className="text-sm font-normal text-muted tabular-nums">{counts}</span>}
      </Button>
      <Dialog open={open} onClose={() => setOpen(false)} title={t("milestones.checks.title")} wide>
        <Parts
          inside
          parts={[
            purposeChecks.length > 0 && {
              key: "purposes",
              title: t("nav.purposes"),
              count: unchecked,
              content: <Purposes checks={purposeChecks} />,
            },
            withRules && { key: "rules", title: t("rules.tab.rules"), count: rules.length, content: <Rules rules={rules} /> },
            !!recordCoverage && { key: "coverage", title: t("milestones.recordCoverage"), content: <Coverage coverage={recordCoverage} /> },
          ]}
        />
      </Dialog>
    </>
  );
}
