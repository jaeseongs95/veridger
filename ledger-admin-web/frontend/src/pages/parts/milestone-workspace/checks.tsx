// SPDX-License-Identifier: AGPL-3.0-or-later
// What to look at before the release: the work rules, how far the records are checked, the purposes. Closed until asked for,
// with the number of rules and of purposes that are not checked in its title.
import type { ReactNode } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Disclosure } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Markdown } from "@/ui/markdown";
import { Code, TextLink } from "@/ui/text";
import type { WorkspaceProps } from "./types";

const Part = ({ title, count, children }: { title: string; count?: number; children: ReactNode }) => (
  <div className="space-y-2">
    <h3 className="font-semibold">
      {title}
      {count !== undefined && <span className="ml-2 font-normal text-muted tabular-nums">{count}</span>}
    </h3>
    {children}
  </div>
);

export function ReleaseChecks() {
  const { milestone, project, beforeReleaseRules: rules, recordCoverage, purposeChecks } = useProps<WorkspaceProps>();
  const withRules = milestone.status === "ACTIVE" && rules.length > 0;
  if (!withRules && !recordCoverage && purposeChecks.length === 0) return null;
  const scope = { project, milestone: milestone.name };
  const unchecked = purposeChecks.filter((check) => check.standing !== "CHECKED").length;
  const summary = [purposeChecks.length > 0 && t("milestones.checks.purposes", unchecked), withRules && t("milestones.checks.rules", rules.length)].filter(Boolean).join(" · ");
  return (
    <Disclosure
      title={
        <span className="flex flex-wrap items-baseline gap-x-3">
          {t("milestones.checks.title")}
          {summary && <span className="text-sm font-normal text-muted">{summary}</span>}
        </span>
      }
    >
      <div className="space-y-5">
        {withRules && (
          <Part title={t("milestones.checks.rulesTitle")} count={rules.length}>
            <p className="text-sm text-muted">
              {t("milestones.rules.hint")} <TextLink href={`/projects/${encodeURIComponent(project)}/rules`}>{t("milestones.rules.open")}</TextLink>
            </p>
            {rules.map((rule) => (
              <details key={rule.ruleId}>
                <summary className="min-h-6 touch:min-h-11 font-medium">{[rule.ruleId, label("ruleLevel", rule.level), rule.title].join(" · ")}</summary>
                <Markdown text={rule.body} className="pt-2" />
              </details>
            ))}
          </Part>
        )}
        {recordCoverage && (
          <Part title={t("milestones.recordCoverage")}>
            <ul className="space-y-1">
              {recordCoverage.kinds.map((one) => (
                <li key={one.kind} className="flex flex-wrap gap-x-3">
                  <span className="font-medium">{label("entity", one.kind.toLowerCase())}</span>
                  {Object.entries(one.counts)
                    .filter(([, count]) => count > 0)
                    .map(([standing, count]) => (
                      <TextLink key={standing} href={href("/coverage", { ...scope, kind: one.kind.toLowerCase(), standing })}>
                        {label("coverageStanding", standing)} {count}
                      </TextLink>
                    ))}
                </li>
              ))}
            </ul>
            <TextLink href={href("/coverage", scope)}>{t("recordCoverage.title")}</TextLink>
          </Part>
        )}
        {purposeChecks.length > 0 && (
          <Part title={t("milestones.purposes")}>
            <ul className="space-y-2">
              {purposeChecks.map((check) => (
                <li key={check.purpose.id} className="space-y-0.5">
                  <p className="flex flex-wrap items-center gap-x-3">
                    <Status state={check.standing}>{label("purposeStanding", check.standing)}</Status>
                    <Code className="text-muted">{check.purpose.id}</Code>
                  </p>
                  <p>{check.purpose.text}</p>
                </li>
              ))}
            </ul>
            <TextLink href={href("/purposes", scope)}>{t("milestones.purposes.open")}</TextLink>
          </Part>
        )}
      </div>
    </Disclosure>
  );
}
