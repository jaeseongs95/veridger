// SPDX-License-Identifier: AGPL-3.0-or-later
// What to look at before the release: the purposes, the work rules, how far the records are checked. A button that says how many
// purposes are not checked and how many rules there are opens them in a popup, one tab each, so the list of the page stays in place.
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Facts } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { Parts } from "@/ui/parts";
import { Status } from "@/ui/status";
import { Code, TextLink } from "@/ui/text";
import type { PurposeCheck, RecordCoverage, Rule, WorkspaceProps } from "./types";

const standingOf = (check: PurposeCheck) => <Status state={check.standing}>{label("purposeStanding", check.standing)}</Status>;

/** The purposes that are not checked stand first. A row shows the beginning of its sentence and opens the whole of it. */
function Purposes({ checks, unchecked }: { checks: PurposeCheck[]; unchecked: number }) {
  const { project, milestone } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const rows = checks.toSorted((a, b) => Number(a.standing === "CHECKED") - Number(b.standing === "CHECKED"));
  const check = checks.find((one) => one.purpose.id === opened);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted">{t("milestones.checks.purposes", unchecked)}</p>
      <Records
        name="workspace-purposes"
        label={t("milestones.purposes")}
        rows={rows}
        rowKey={(one) => one.purpose.id}
        onOpen={(one) => setOpened(one.purpose.id)}
        columns={[
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.purpose.id}</Code> },
          { key: "state", header: t("common.state"), cell: standingOf },
          { key: "text", header: t("nav.purposes"), main: true, cell: (one) => <span className="line-clamp-2 break-words whitespace-normal">{one.purpose.text}</span> },
        ]}
        item={(one) => ({ title: one.purpose.text, subtitle: one.purpose.id, status: standingOf(one) })}
        empty={null}
      />
      <TextLink href={href("/purposes", { project, milestone: milestone.name })}>{t("milestones.purposes.open")}</TextLink>
      <Dialog open={!!check} onClose={() => setOpened(null)} title={check?.purpose.id ?? ""}>
        {check && (
          <div className="space-y-3">
            {standingOf(check)}
            <p className="break-words whitespace-pre-wrap">{check.purpose.text}</p>
          </div>
        )}
      </Dialog>
    </div>
  );
}

/** One rule at a time is read: a row opens its text. */
function Rules({ rules }: { rules: Rule[] }) {
  const { project } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const rule = rules.find((one) => one.ruleId === opened);
  return (
    <div className="space-y-3">
      <p className="text-sm text-muted">
        {t("milestones.rules.hint")} <TextLink href={`/projects/${encodeURIComponent(project)}/rules`}>{t("milestones.rules.open")}</TextLink>
      </p>
      <Records
        name="workspace-rules"
        label={t("milestones.checks.rulesTitle")}
        rows={rules}
        rowKey={(one) => one.ruleId}
        onOpen={(one) => setOpened(one.ruleId)}
        columns={[
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.ruleId}</Code> },
          { key: "level", header: t("rules.field.level"), cell: (one) => label("ruleLevel", one.level) },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
        ]}
        item={(one) => ({ title: one.title, subtitle: one.ruleId, facts: [label("ruleLevel", one.level)] })}
        empty={null}
      />
      <Dialog open={!!rule} onClose={() => setOpened(null)} title={rule?.title ?? ""} description={rule && `${rule.ruleId} · ${label("ruleLevel", rule.level)}`} wide>
        {rule && <Markdown text={rule.body} />}
      </Dialog>
    </div>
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
                    {label("coverageStanding", standing)} {count}
                  </TextLink>
                ))}
            </span>,
          ];
        })}
      />
      <TextLink href={href("/coverage", scope)}>{t("recordCoverage.title")}</TextLink>
    </div>
  );
}

export function ReleaseChecks() {
  const { milestone, beforeReleaseRules: rules, recordCoverage, purposeChecks } = useProps<WorkspaceProps>();
  const [open, setOpen] = useState(false);
  const withRules = milestone.status === "ACTIVE" && rules.length > 0;
  if (!withRules && !recordCoverage && purposeChecks.length === 0) return null;
  const unchecked = purposeChecks.filter((check) => check.standing !== "CHECKED").length;
  const counts = [unchecked > 0 && t("milestones.checks.purposesShort", unchecked), withRules && t("milestones.checks.rules", rules.length)].filter(Boolean).join(" · ");
  return (
    <>
      <Button onClick={() => setOpen(true)} aria-haspopup="dialog" className="h-auto min-h-8 flex-wrap gap-x-2 gap-y-0 py-1 whitespace-normal touch:min-h-11">
        <span>{t("milestones.checks.title")}</span>
        {counts && <span className="text-sm font-normal text-muted tabular-nums">{counts}</span>}
      </Button>
      <Dialog open={open} onClose={() => setOpen(false)} title={t("milestones.checks.title")} wide>
        <Parts
          inside
          parts={[
            purposeChecks.length > 0 && { key: "purposes", title: t("nav.purposes"), count: unchecked, content: <Purposes checks={purposeChecks} unchecked={unchecked} /> },
            withRules && { key: "rules", title: t("rules.tab.rules"), count: rules.length, content: <Rules rules={rules} /> },
            !!recordCoverage && { key: "coverage", title: t("milestones.recordCoverage"), content: <Coverage coverage={recordCoverage} /> },
          ]}
        />
      </Dialog>
    </>
  );
}
